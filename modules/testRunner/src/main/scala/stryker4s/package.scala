import stryker4s.model.MutantId
import stryker4s.testrunner.TestInterfaceMapper
import stryker4s.testrunner.api.{CoverageTestNameMap, TestDefinition, TestFile, TestFileId}

import java.util.Collections
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicIntegerArray, AtomicReference}
import java.util.concurrent.{ConcurrentHashMap, TimeUnit}
import scala.collection.concurrent.TrieMap
import scala.concurrent.duration.FiniteDuration

package object stryker4s {

  /** object to collect coverage analysis on the mutated code
    */
  object coverage {

    /** We have no idea how tests will run their code, so the coverage analysis needs to be able to handle concurrency
      */
    private val mutantCoverage = TrieMap.empty[MutantId, java.util.Set[TestFileId]]

    private val tests = TrieMap.empty[TestFileId, TestFile]

    private val activeTest = new AtomicReference[TestFileId](TestFileId(-1))

    /** If we are currently collecting coverage analysis. If not we can skip it for performance
      */
    private val collectCoverage = new AtomicBoolean()

    /** How many mutant ids the coverage cache holds before it grows
      */
    private val InitialMutantCapacity = 1024

    /** For each mutant id, the id of the last test that covered it plus one (0 for none).
      *
      * The instrumented code calls `coverMutant` every time it runs a mutated statement, which can be a hot path that
      * the tests themselves measure. This cache lets a mutant covered again by the same test return without allocating;
      * only the first time a test covers a mutant is it recorded in `mutantCoverage`. Lost updates (a race between two
      * tests, or a write to an array that is being grown) only cause a mutant to be recorded again, which is harmless
      */
    private val lastCoveringTest = new AtomicReference(new AtomicIntegerArray(InitialMutantCapacity))

    /** Add a mutant to the current coverage report
      */
    def coverMutant(id: Int): Unit =
      if (collectCoverage.get()) {
        val currentTest = activeTest.get
        if (currentTest.value != -1) {
          val lastCovering = lastCoveringTestOf(id)
          val marker = currentTest.value + 1
          if (lastCovering.get(id) != marker) {
            lastCovering.set(id, marker)
            record(MutantId(id), currentTest)
          }
        }
      }

    /** Add mutants to the current coverage report. Code instrumented by older versions of Stryker4s calls this, newer
      * versions call `coverMutant(id: Int)` once per mutant, which does not allocate a varargs array on every call
      */
    def coverMutant(ids: Int*): Unit = ids.foreach(id => coverMutant(id))

    private def lastCoveringTestOf(id: Int): AtomicIntegerArray = {
      val current = lastCoveringTest.get
      if (id < current.length) current
      else lastCoveringTest.updateAndGet(array => if (id < array.length) array else grown(array, id))
    }

    private def grown(array: AtomicIntegerArray, id: Int): AtomicIntegerArray = {
      val larger = new AtomicIntegerArray(math.max(id + 1, array.length * 2))
      (0 until array.length).foreach(i => larger.set(i, array.get(i)))
      larger
    }

    private def record(mutant: MutantId, test: TestFileId): Unit = {
      val _ = mutantCoverage.getOrElseUpdate(mutant, Collections.newSetFromMap(new ConcurrentHashMap())).add(test)
    }

    /** Add the test selector to the currently active test.
      *
      * This is either the single test inside a suite if the framework supports it, or the name of the entire suite
      */
    protected[stryker4s] def appendDefinitionToActiveTest(definition: TestDefinition) =
      if (collectCoverage.get()) {
        val currentTestId = activeTest.get
        synchronized {
          tests.get(currentTestId).foreach { test =>
            tests.update(currentTestId, test.addDefinitions(definition))
          }
        }
      }

    private val testIds = new AtomicInteger(0)

    /** Set the currently running test.
      *
      * This is to map the covered mutants with the test that was running at that time
      */
    protected[stryker4s] def setActiveTest(testName: String) =
      if (collectCoverage.get()) {
        val testId = TestFileId(testIds.getAndIncrement())
        val test = TestFile(testName, Seq.empty)
        tests.update(testId, test)
        activeTest.set(testId)
      }

    /** Collect coverage analysis during the provided function and return it in a tuple
      */
    protected[stryker4s] def collectCoverage[A](f: => A): (A, CoverageTestNameMap) = try {
      collectCoverage.set(true)

      val result = f

      (result, report())
    } finally {
      collectCoverage.set(false)
      mutantCoverage.clear()
      lastCoveringTest.set(new AtomicIntegerArray(InitialMutantCapacity))
      tests.clear()
      activeTest.set(TestFileId(-1))
      testIds.set(0)
    }

    /** Time a given function and return the result and the duration of that function as a tuple
      */
    protected[stryker4s] def timed[A](f: => A): (FiniteDuration, A) = {
      val start = System.nanoTime()
      val result = f
      val duration = FiniteDuration(System.nanoTime() - start, TimeUnit.NANOSECONDS)
      (duration, result)
    }

    /** Build the coverage report from the collected data
      */
    private def report(): CoverageTestNameMap = {
      import scala.jdk.CollectionConverters.*
      TestInterfaceMapper.toCoverageMap(mutantCoverage.map { case (k, v) => k -> v.asScala.toSeq }, tests.toMap)
    }
  }

  // Starting value of -1 means none
  private val activeMutationRef: AtomicInteger = new AtomicInteger(-1)

  def activeMutation: Int = activeMutationRef.get()

  protected[stryker4s] def activeMutation_=(mutation: Int): Unit = activeMutationRef.set(mutation)

}
