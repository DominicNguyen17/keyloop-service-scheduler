# AI Collaboration Log

Running record of prompts given to AI tools, decisions taken, and revisions made to AI output.
Feeds the **AI Collaboration Narrative** in `README.md` and the GenAI section of the System Design Document.

**Scenario:** A — The Unified Service Scheduler
**AI tools:** Claude Code (Claude Opus 5.5)

## How to use this log

Add one entry per meaningful interaction. Keep it honest: record what the AI got wrong and how you caught it, not only what went right.

- **Prompt**: what was asked, verbatim or summarized.
- **AI output**: what came back, in brief.
- **Decision**: accepted, revised or rejected, and why.
- **Verification**: how it was checked (tests, manual run, review, docs).

---

## Entry template

```markdown
### YYYY-MM-DD — <short title>
- **Phase:** Design | Implementation | Testing | Docs
- **Tool:** <tool / model>
- **Prompt:** <what was asked>
- **AI output:** <summary of the response>
- **Decision:** Accepted | Revised | Rejected — <reason>
- **Revisions made:** <what was changed by hand or by follow-up prompt>
- **Verification:** <test, run, review>
```

---

## Entries

### 2026-12-16 — Scenario selection and AI log setup
- **Phase:** Design
- **Tool:** Claude Code (Claude Opus 5.5)
- **Prompt:** "I choose Scenario A and now create for me file docs/ai-log.md to record prompts, decisions, and revisions made to AI outputs."
- **AI output:** Read the challenge brief and created this log with a reusable entry template.
- **Decision:** Accepted.
- **Revisions made:** None yet.
- **Verification:** Checked that the template covers the brief's evaluation criterion "AI Engineering & Verification" (directing, verifying, owning AI output).

**Scenario A requirements (from brief), tracked for later verification:**
1. Resource-constrained booking: request an appointment for a vehicle, service type and dealership at a desired time.
2. Real-time availability: a ServiceBay **and** a qualified Technician must both be free for the entire service duration.
3. Confirmed appointment record: persist an Appointment linking customer, vehicle, technician and service bay.

**Open decisions (to settle and log):**
- Backend or frontend as the fully implemented layer.
- Tech stack.
- How to prevent double-booking under concurrent requests.
