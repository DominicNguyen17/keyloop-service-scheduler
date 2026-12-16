package com.keyloop.scheduler.booking;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

import com.keyloop.scheduler.common.BusinessRuleException;
import com.keyloop.scheduler.common.ConflictException;
import com.keyloop.scheduler.common.NotFoundException;
import com.keyloop.scheduler.customer.Customer;
import com.keyloop.scheduler.customer.CustomerRepository;
import com.keyloop.scheduler.customer.Vehicle;
import com.keyloop.scheduler.customer.VehicleRepository;
import com.keyloop.scheduler.dealership.Dealership;
import com.keyloop.scheduler.dealership.DealershipRepository;
import com.keyloop.scheduler.dealership.ServiceBayRepository;
import com.keyloop.scheduler.dealership.ServiceType;
import com.keyloop.scheduler.dealership.ServiceTypeRepository;
import com.keyloop.scheduler.dealership.TechnicianRepository;
import lombok.RequiredArgsConstructor;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Books appointments: validates the request against the business rules, lets {@link ResourceAllocator}
 * pick a technician and bay, and stores the result. Responses are mapped inside the transaction because
 * open-in-view is off and the entity's associations are lazy.
 */
@Service
@RequiredArgsConstructor
public class BookingService {

	private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
	private static final String EXCLUSION_VIOLATION = "23P01";

	private final AppointmentRepository appointments;
	private final DealershipRepository dealerships;
	private final ServiceTypeRepository serviceTypes;
	private final CustomerRepository customers;
	private final VehicleRepository vehicles;
	private final TechnicianRepository technicians;
	private final ServiceBayRepository bays;
	private final AppointmentMapper mapper;

	/**
	 * Checks the rules in a fixed order (404, 422, 409), assigns resources and inserts a CONFIRMED appointment.
	 * Locks the dealership row, then the vehicle row, so concurrent bookings that could collide run one at a
	 * time; always in that order and one row each, so the locks cannot form a cycle. Relies on READ COMMITTED:
	 * statements after a lock wait see the winner's committed row (REPEATABLE READ would break the pre-checks).
	 */
	@Transactional
	public AppointmentResponse book(BookAppointmentRequest request) {
		// ponytail: per-dealership serialisation caps booking throughput at one dealership; upgrade path is the
		// exclusion constraints alone plus a bounded retry on 23P01/40P01, without this lock (design §5).
		Dealership dealership = found(dealerships.findByIdForUpdate(request.dealershipId()), "Dealership",
				request.dealershipId());
		ServiceType serviceType = found(serviceTypes.findById(request.serviceTypeId()), "Service type",
				request.serviceTypeId());
		Customer customer = found(customers.findById(request.customerId()), "Customer", request.customerId());
		Vehicle vehicle = found(vehicles.findByIdForUpdate(request.vehicleId()), "Vehicle", request.vehicleId());
		Instant start = request.startTime();
		Interval requested = new Interval(start, start.plus(Duration.ofMinutes(serviceType.getDurationMinutes())));

		requireFutureStart(start);
		requireWithinOpeningHours(dealership, requested);
		requireOwnedBy(vehicle, customer);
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
		appointment.setStartTime(requested.start());
		appointment.setEndTime(requested.end());
		appointment.setStatus(AppointmentStatus.CONFIRMED);
		try {
			return mapper.toResponse(appointments.saveAndFlush(appointment));
		}
		catch (DataIntegrityViolationException ex) {
			throw asConflict(ex, dealership, vehicle, requested);
		}
	}

	@Transactional(readOnly = true)
	public AppointmentResponse get(long id) {
		return mapper.toResponse(found(appointments.findById(id), "Appointment", id));
	}

	/** Every appointment, of any status, that starts on {@code date} in the dealership's time zone. */
	@Transactional(readOnly = true)
	public List<AppointmentResponse> list(long dealershipId, LocalDate date) {
		Dealership dealership = found(dealerships.findById(dealershipId), "Dealership", dealershipId);
		ZoneId zone = ZoneId.of(dealership.getTimeZone());
		return mapper.toResponses(appointments.findStartingBetween(dealershipId, date.atStartOfDay(zone).toInstant(),
				date.plusDays(1).atStartOfDay(zone).toInstant()));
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

	private static void requireOwnedBy(Vehicle vehicle, Customer customer) {
		if (!vehicle.getCustomer().getId().equals(customer.getId())) {
			throw new BusinessRuleException("VEHICLE_NOT_OWNED_BY_CUSTOMER",
					"Vehicle with id %d does not belong to customer with id %d".formatted(vehicle.getId(),
							customer.getId()));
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
				"Vehicle with id %d already has a confirmed appointment overlapping the requested time"
					.formatted(vehicle.getId()));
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
