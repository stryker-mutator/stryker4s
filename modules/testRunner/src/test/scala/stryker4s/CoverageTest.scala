package stryker4s

import stryker4s.model.MutantId
import stryker4s.testrunner.api.TestFileId

import java.lang.management.ManagementFactory

class CoverageTest extends munit.FunSuite {

  private val threads = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]

  test("covering a mutant again in the same test allocates nothing") {
    val (allocated, report) = coverage.collectCoverage {
      coverage.setActiveTest("FooTest")
      // Records each mutant once, and lets the JIT compile the loop before measuring
      coverThreeMutants(times = 10000)
      val before = threads.getCurrentThreadAllocatedBytes
      coverThreeMutants(times = 100000)
      threads.getCurrentThreadAllocatedBytes - before
    }

    assertEquals(report.testsByMutant.keySet, Set(MutantId(0), MutantId(1), MutantId(2000)))
    assert(allocated < 1024L, s"$allocated bytes allocated over 300000 calls")
  }

  test("a mutant covered by two tests is reported for both") {
    val (_, report) = coverage.collectCoverage {
      coverage.setActiveTest("FooTest")
      coverage.coverMutant(0)
      coverage.setActiveTest("BarTest")
      coverage.coverMutant(0)
      coverage.coverMutant(0)
    }

    assertEquals(report.testsByMutant(MutantId(0)).testFileIds.toSet, Set(TestFileId(0), TestFileId(1)))
  }

  private def coverThreeMutants(times: Int): Unit = {
    var i = 0
    while (i < times) {
      coverage.coverMutant(0)
      coverage.coverMutant(1)
      // Past the initial capacity of the cache, so it has to grow
      coverage.coverMutant(2000)
      i += 1
    }
  }
}
