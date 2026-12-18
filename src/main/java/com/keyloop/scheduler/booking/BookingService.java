package com.keyloop.scheduler.booking;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import com.keyloop.scheduler.common.ApiException;
import com.keyloop.scheduler.common.BusinessRuleException;
import com.keyloop.scheduler.common.ConflictException;
import com.keyloop.scheduler.common.InvalidFieldsException;
import com.keyloop.scheduler.common.NotFoundException;
import com.keyloop.scheduler.customer.Customer;
import com.keyloop.scheduler.customer.CustomerRepository;
import com.keyloop.scheduler.customer.PhoneNumberNormalizer;
import com.keyloop.scheduler.customer.RegistrationPlate;
import com.keyloop.scheduler.customer.Vehicle;
import com.keyloop.scheduler.customer.VehicleRepository;
import com.keyloop.scheduler.dealership.Dealership;
import com.keyloop.scheduler.dealership.DealershipRepository;
import com.keyloop.scheduler.dealership.ServiceBayRepository;
import com.keyloop.scheduler.dealership.ServiceType;
import com.keyloop.scheduler.dealership.ServiceTypeRepository;
import com.keyloop.scheduler.dealership.TechnicianRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Books appointments for guests: validates the request against the business rules, finds or creates the customer
 * and vehicle, lets {@link ResourceAllocator} pick a technician and bay, and stores the result. Responses are mapped
 * inside the transaction because open-in-view is off and the entity's associations are lazy.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BookingService {

	private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
	private static final String EXCLUSION_VIOLATION = "23P01";
	private static final String BOOKING_TIMER = "scheduler.booking";
	private static final String CANCELLED_COUNTER = "scheduler.appointments.cancelled";
	private static final List<String> OUTCOMES = List.of("confirmed", "no_capacity", "conflict", "rejected", "error");

	private final AppointmentRepository appointments;
	private final DealershipRepository dealerships;
	private final ServiceTypeRepository serviceTypes;
	private final CustomerRepository customers;
	private final VehicleRepository vehicles;
	private final TechnicianRepository technicians;
	private final ServiceBayRepository bays;
	private final AppointmentMapper mapper;
	private final MeterRegistry meterRegistry;

	/** Every booking outcome and the cancel counter exist at 0 from startup, before their first event. */
	@PostConstruct
	void registerMeters() {
		OUTCOMES.forEach(outcome -> meterRegistry.timer(BOOKING_TIMER, "outcome", outcome));
		meterRegistry.counter(CANCELLED_COUNTER);
	}

	/**
	 * Checks the rules in the order of design §5 (404, 400, 422, 409), finds or creates the customer by phone and
	 * the vehicle by plate, assigns resources and inserts a CONFIRMED appointment. A rejected booking rolls back
	 * everything, including a customer or vehicle it created.
	 * <p>
	 * Locks, always in this order and at most one row of each, so they cannot form a cycle: the dealership row;
	 * then the customer's phone, implicitly, when its insert waits for a concurrent uncommitted insert of the same
	 * phone; then the vehicle row. Relies on READ COMMITTED: statements after a lock wait see the winner's
	 * committed row (REPEATABLE READ would break the find-or-create and the pre-checks).
	 * <p>
	 * Every call is timed as {@code scheduler.booking} by outcome and writes one INFO line with ids only.
	 */
	@Transactional
	public BookingConfirmation book(BookAppointmentRequest request) {
		Timer.Sample sample = Timer.start(meterRegistry);
		BookingReference reference = BookingReference.generate();
		Appointment appointment;
		BookingConfirmation confirmation;
		try {
			appointment = insert(request, reference.hash());
			confirmation = mapper.toConfirmation(appointment, reference.token());
		}
		catch (ApiException | InvalidFieldsException ex) {
			String code = ex instanceof ApiException api ? api.getCode() : "VALIDATION_FAILED";
			String outcome = switch (code) {
				case "NO_CAPACITY" -> "no_capacity";
				case "VEHICLE_ALREADY_BOOKED" -> "conflict";
				default -> "rejected";
			};
			recordOutcome(sample, request, outcome).addKeyValue("code", code).log("Booking refused");
			throw ex;
		}
		catch (RuntimeException ex) {
			recordOutcome(sample, request, "error").addKeyValue("code", "INTERNAL_ERROR").log("Booking failed");
			throw ex;
		}
		// ponytail: recorded after mapping but before commit, so a failed commit still counts as confirmed (and a
		// cancel as cancelled); move metrics and log to an afterCommit synchronization if that edge ever matters.
		recordOutcome(sample, request, "confirmed")
			.addKeyValue("appointmentId", appointment.getId())
			.addKeyValue("technicianId", appointment.getTechnician().getId())
			.addKeyValue("bayId", appointment.getServiceBay().getId())
			.log("Booking confirmed");
		return confirmation;
	}

	/** The checks, the find-or-create and the insert of {@link #book}, which owns the transaction. */
	private Appointment insert(BookAppointmentRequest request, byte[] referenceHash) {
		// ponytail: per-dealership serialisation caps booking throughput at one dealership; upgrade path is the
		// exclusion constraints alone plus a bounded retry on 23P01/40P01, without this lock (design §5).
		Dealership dealership = found(dealerships.findByIdForUpdate(request.dealershipId()), "Dealership",
				request.dealershipId());
		ServiceType serviceType = found(serviceTypes.findById(request.serviceTypeId()), "Service type",
				request.serviceTypeId());
		GuestKeys guest = normalise(request, dealership);
		Instant start = request.startTime();
		Interval requested = new Interval(start, start.plus(Duration.ofMinutes(serviceType.getDurationMinutes())));

		requireFutureStart(start);
		requireWithinOpeningHours(dealership, requested);
		Customer customer = findOrCreateCustomer(request.customer(), guest.phone());
		Vehicle vehicle = findOrCreateVehicle(request.vehicle(), guest, customer);
		List<Long> qualifiedTechnicianIds = technicians.findQualifiedActiveIds(dealership.getId(), serviceType.getId());
		requireOffered(qualifiedTechnicianIds, dealership, serviceType);
		requireVehicleFree(vehicle, requested);
		Allocation allocation = allocate(dealership, requested, qualifiedTechnicianIds);

		Appointment appointment = new Appointment();
		appointment.setDealership(dealership);
		appointment.setCustomer(customer);
		appointment.setVehicle(vehicle);
		appointment.setServiceType(serviceType);
		appointment.setTechnician(technicians.getReferenceById(allocation.technicianId()));
		appointment.setServiceBay(bays.getReferenceById(allocation.bayId()));
		appointment.setBookingReferenceHash(referenceHash);
		appointment.setStartTime(requested.start());
		appointment.setEndTime(requested.end());
		appointment.setStatus(AppointmentStatus.CONFIRMED);
		try {
			return appointments.saveAndFlush(appointment);
		}
		catch (DataIntegrityViolationException ex) {
			throw asConflict(ex, dealership, vehicle, requested);
		}
	}

	/** The confirmation for a booking reference. */
	@Transactional(readOnly = true)
	public BookingConfirmation get(String bookingReference) {
		return appointments.findByBookingReferenceHash(BookingReference.hashOf(bookingReference))
			.map(appointment -> mapper.toConfirmation(appointment, bookingReference))
			.orElseThrow(BookingService::noMatchingReference);
	}

	/**
	 * Cancels a CONFIRMED appointment that has not started, checked in this order: 404, 409 {@code INVALID_STATE},
	 * 422 {@code APPOINTMENT_ALREADY_STARTED}. Locks only the appointment row and waits on nothing else while holding
	 * it, so it cannot form a lock cycle with a booking; concurrent cancels queue on the lock and the second one sees
	 * CANCELLED.
	 */
	@Transactional
	public BookingConfirmation cancel(String bookingReference) {
		Appointment appointment = appointments
			.findByBookingReferenceHashForUpdate(BookingReference.hashOf(bookingReference))
			.orElseThrow(BookingService::noMatchingReference);
		if (appointment.getStatus() != AppointmentStatus.CONFIRMED) {
			throw new ConflictException("INVALID_STATE", "This appointment is already " + appointment.getStatus());
		}
		if (!appointment.getStartTime().isAfter(Instant.now())) {
			ZoneId zone = ZoneId.of(appointment.getDealership().getTimeZone());
			throw new BusinessRuleException("APPOINTMENT_ALREADY_STARTED",
					"This appointment started at %s (%s) on %s and can no longer be cancelled".formatted(
							localTime(appointment.getStartTime(), zone), zone,
							appointment.getStartTime().atZone(zone).toLocalDate()));
		}
		appointment.setStatus(AppointmentStatus.CANCELLED);
		BookingConfirmation confirmation = mapper.toConfirmation(appointment, bookingReference);
		meterRegistry.counter(CANCELLED_COUNTER).increment();
		return confirmation;
	}

	/**
	 * Free start times for the service on the dealership's local {@code date}, by the same rules as booking minus
	 * the vehicle. Advisory and lock-free: {@link #book} stays the authority.
	 */
	@Transactional(readOnly = true)
	public AvailabilityResponse availability(long dealershipId, long serviceTypeId, LocalDate date) {
		Dealership dealership = found(dealerships.findById(dealershipId), "Dealership", dealershipId);
		ServiceType serviceType = found(serviceTypes.findById(serviceTypeId), "Service type", serviceTypeId);
		List<Long> qualifiedTechnicianIds = technicians.findQualifiedActiveIds(dealershipId, serviceTypeId);
		requireOffered(qualifiedTechnicianIds, dealership, serviceType);
		ZoneId zone = ZoneId.of(dealership.getTimeZone());
		List<BookedSlot> bookings = appointments.findConfirmedSlotsOverlapping(dealershipId,
				date.atStartOfDay(zone).toInstant(), date.plusDays(1).atStartOfDay(zone).toInstant());
		List<Interval> slots = ResourceAllocator.freeSlots(date,
				new OpeningHours(zone, dealership.getOpensAt(), dealership.getClosesAt()),
				Duration.ofMinutes(serviceType.getDurationMinutes()), Instant.now(), qualifiedTechnicianIds,
				bays.findActiveIds(dealershipId), bookings);
		return mapper.toAvailability(dealership, serviceType, date, slots);
	}

	/** Every appointment, of any status, that starts on {@code date} in the dealership's time zone. */
	@Transactional(readOnly = true)
	public List<DayViewAppointment> list(long dealershipId, LocalDate date) {
		Dealership dealership = found(dealerships.findById(dealershipId), "Dealership", dealershipId);
		ZoneId zone = ZoneId.of(dealership.getTimeZone());
		return mapper.toDayView(appointments.findStartingBetween(dealershipId, date.atStartOfDay(zone).toInstant(),
				date.plusDays(1).atStartOfDay(zone).toInstant()));
	}

	/** Stops the timer under {@code outcome} and starts the booking log line: ids only, never personal data. */
	private LoggingEventBuilder recordOutcome(Timer.Sample sample, BookAppointmentRequest request, String outcome) {
		long durationNanos = sample.stop(meterRegistry.timer(BOOKING_TIMER, "outcome", outcome));
		return log.atInfo()
			.addKeyValue("outcome", outcome)
			.addKeyValue("dealershipId", request.dealershipId())
			.addKeyValue("serviceTypeId", request.serviceTypeId())
			.addKeyValue("durationMs", TimeUnit.NANOSECONDS.toMillis(durationNanos));
	}

	/** Phone in E.164 (national numbers read in the dealership's country), plate normalised, VIN upper case. */
	private record GuestKeys(String phone, String registration, String vin) {
	}

	/** Both field errors at once, in the same 400 shape as Bean Validation's. */
	private static GuestKeys normalise(BookAppointmentRequest request, Dealership dealership) {
		Map<String, String> errors = new HashMap<>();
		String phone = null;
		String registration = null;
		String rawPhone = request.customer().phone();
		try {
			phone = PhoneNumberNormalizer.toE164(rawPhone, dealership.getCountryCode());
		}
		catch (IllegalArgumentException ex) {
			errors.put("customer.phone", PhoneNumberNormalizer.carriesCountryCode(rawPhone) ? ex.getMessage()
					: ex.getMessage() + " (the dealership's country)");
		}
		try {
			registration = RegistrationPlate.normalise(request.vehicle().registration());
		}
		catch (IllegalArgumentException ex) {
			errors.put("vehicle.registration", ex.getMessage());
		}
		if (!errors.isEmpty()) {
			throw new InvalidFieldsException(errors);
		}
		String vin = request.vehicle().vin();
		return new GuestKeys(phone, registration, vin == null ? null : vin.toUpperCase(Locale.ROOT));
	}

	/** Never updates an existing customer: the phone is not verified, so the request cannot be trusted with it. */
	private Customer findOrCreateCustomer(BookAppointmentRequest.CustomerDetails details, String phone) {
		customers.insertIfPhoneIsNew(details.name(), phone, details.email());
		return customers.findByPhone(phone)
			.orElseThrow(() -> new IllegalStateException("Customer missing right after insert-if-new"));
	}

	/**
	 * Never updates an existing vehicle and never moves it to another customer. A plate that is still missing after
	 * the insert means the insert was skipped for the VIN, which another vehicle has.
	 * <p>
	 * "No row with this plate after the insert" means a committed VIN clash only because vehicle rows are never
	 * updated or deleted; revisit this if that ever changes.
	 */
	private Vehicle findOrCreateVehicle(BookAppointmentRequest.VehicleDetails details, GuestKeys guest,
			Customer customer) {
		vehicles.insertIfNew(customer.getId(), guest.registration(), guest.vin(), details.make(), details.model());
		Vehicle vehicle = vehicles.findByRegistrationForUpdate(guest.registration())
			.orElseThrow(() -> new BusinessRuleException("VIN_ALREADY_REGISTERED",
					"VIN %s is already registered to another vehicle".formatted(guest.vin())));
		if (!vehicle.getCustomer().getId().equals(customer.getId())) {
			throw new BusinessRuleException("VEHICLE_NOT_OWNED_BY_CUSTOMER", ("Vehicle %s is registered to another "
					+ "customer. Ownership changes are made by the dealership, not through online booking.")
				.formatted(vehicle.getRegistration()));
		}
		return vehicle;
	}

	/** Never echoes the reference. */
	private static NotFoundException noMatchingReference() {
		return new NotFoundException("No appointment matches this booking reference");
	}

	private static <T> T found(Optional<T> entity, String resource, long id) {
		return entity.orElseThrow(() -> new NotFoundException(resource, id));
	}

	private static void requireFutureStart(Instant start) {
		if (start.isBefore(Instant.now())) {
			throw new BusinessRuleException("START_IN_PAST", "Requested start time " + start + " is in the past");
		}
	}

	private static void requireWithinOpeningHours(Dealership dealership, Interval requested) {
		ZoneId zone = ZoneId.of(dealership.getTimeZone());
		if (!new OpeningHours(zone, dealership.getOpensAt(), dealership.getClosesAt()).contains(requested)) {
			throw new BusinessRuleException("OUTSIDE_OPENING_HOURS",
					"Requested time %s-%s is outside opening hours %s-%s (%s)".formatted(
							localTime(requested.start(), zone), localTime(requested.end(), zone),
							HH_MM.format(dealership.getOpensAt()), HH_MM.format(dealership.getClosesAt()), zone));
		}
	}

	private static void requireOffered(List<Long> qualifiedTechnicianIds, Dealership dealership,
			ServiceType serviceType) {
		if (qualifiedTechnicianIds.isEmpty()) {
			throw new BusinessRuleException("SERVICE_NOT_OFFERED",
					"No technician at dealership %d is qualified for service type %s".formatted(dealership.getId(),
							serviceType.getCode()));
		}
	}

	private void requireVehicleFree(Vehicle vehicle, Interval requested) {
		if (appointments.existsConfirmedForVehicleOverlapping(vehicle.getId(), requested.start(), requested.end())) {
			throw vehicleAlreadyBooked(vehicle);
		}
	}

	private Allocation allocate(Dealership dealership, Interval requested, List<Long> qualifiedTechnicianIds) {
		List<Long> bayIds = bays.findActiveIds(dealership.getId());
		List<BookedSlot> bookings = appointments.findConfirmedSlotsOverlapping(dealership.getId(), requested.start(),
				requested.end());
		return ResourceAllocator.allocate(requested, qualifiedTechnicianIds, bayIds, bookings)
			.orElseThrow(() -> noCapacity(dealership, requested));
	}

	/**
	 * Backstop for a race the pre-checks missed: an exclusion-constraint violation becomes the same 409 the
	 * pre-check would have given. Any other integrity violation is rethrown unchanged.
	 */
	private static RuntimeException asConflict(DataIntegrityViolationException ex, Dealership dealership,
			Vehicle vehicle, Interval requested) {
		if (ex.getMostSpecificCause() instanceof PSQLException psql
				&& EXCLUSION_VIOLATION.equals(psql.getSQLState())) {
			ServerErrorMessage error = psql.getServerErrorMessage();
			String constraint = error == null ? null : error.getConstraint();
			if ("appointment_vehicle_no_overlap".equals(constraint)) {
				return vehicleAlreadyBooked(vehicle);
			}
			if ("appointment_technician_no_overlap".equals(constraint)
					|| "appointment_bay_no_overlap".equals(constraint)) {
				return noCapacity(dealership, requested);
			}
		}
		return ex;
	}

	private static ConflictException vehicleAlreadyBooked(Vehicle vehicle) {
		return new ConflictException("VEHICLE_ALREADY_BOOKED",
				"Vehicle %s already has a confirmed appointment overlapping the requested time"
					.formatted(vehicle.getRegistration()));
	}

	private static ConflictException noCapacity(Dealership dealership, Interval requested) {
		ZoneId zone = ZoneId.of(dealership.getTimeZone());
		return new ConflictException("NO_CAPACITY",
				"No qualified technician and service bay are both free from %s to %s (%s) on %s at dealership %d"
					.formatted(localTime(requested.start(), zone), localTime(requested.end(), zone), zone,
							requested.start().atZone(zone).toLocalDate(), dealership.getId()));
	}

	private static String localTime(Instant instant, ZoneId zone) {
		return HH_MM.format(instant.atZone(zone));
	}

}
