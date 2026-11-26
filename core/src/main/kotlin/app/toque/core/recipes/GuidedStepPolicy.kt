package app.toque.core.recipes

/** Start and chaining rules shared by guided-cooking buttons and automatic transitions. */
object GuidedStepPolicy {
    fun canRun(step: Step, reviewed: Boolean, machine: StepMachine? = step.machine): Boolean =
        machine?.valid == true && (!step.needsReview || reviewed)

    /** A following setting can start automatically only after any required review. */
    fun canContinue(steps: List<Step>, index: Int, reviewed: Set<Int>, adopted: Map<Int, StepMachine> = emptyMap()): Boolean {
        val step = steps.getOrNull(index) ?: return false
        val previous = steps.getOrNull(index - 1) ?: return false
        val written = step.machine ?: return false
        val machine = adopted[index] ?: written
        val previousMachine = adopted[index - 1] ?: previous.machine ?: return false
        return canRun(previous, index - 1 in reviewed, previousMachine) && canRun(step, index in reviewed, machine) &&
            machine.program != StepProgram.TURBO && previousMachine.program != StepProgram.TURBO &&
            step.weigh == null && (step.text.isBlank() || step.text == written.summary)
    }

    fun chainLength(steps: List<Step>, first: Int, reviewed: Set<Int>, adopted: Map<Int, StepMachine> = emptyMap()): Int {
        val step = steps.getOrNull(first) ?: return 0
        if (!canRun(step, first in reviewed, adopted[first] ?: step.machine)) return 0
        var count = 0
        while (canContinue(steps, first + count + 1, reviewed, adopted)) count++
        return count
    }

    fun turboEnabled(step: Step, reviewed: Boolean, busy: Boolean, turboActive: Boolean, machine: StepMachine? = step.machine): Boolean =
        machine?.program == StepProgram.TURBO && canRun(step, reviewed, machine) && (!busy || turboActive)
}
