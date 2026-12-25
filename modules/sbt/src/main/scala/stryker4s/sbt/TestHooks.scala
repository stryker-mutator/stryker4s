package stryker4s.sbt

import cats.effect.{IO, Resource}
import sbt.{TestOption, Tests}

/** The project's `Tests.Setup` and `Tests.Cleanup` test options.
  *
  * They are functions in the sbt JVM, so they can not be sent to the test-runner processes. sbt runs them in the sbt JVM
  * around a forked test run too: every `Tests.Setup` before the tests start and every `Tests.Cleanup` after they ended,
  * each with sbt's own class loader. Stryker4s runs them the same way around all of its test runners.
  */
object TestHooks {

  def apply(options: Seq[TestOption]): Resource[IO, Unit] = {
    val setups = options.collect { case setup: Tests.Setup => setup.setup }
    val cleanups = options.collect { case cleanup: Tests.Cleanup => cleanup.cleanup }
    // What sbt hands the hooks of a forked test run (`ForkTests`)
    val loader = classOf[Tests.Setup].getClassLoader

    Resource.make(IO.blocking(setups.foreach(_(loader))))(_ => IO.blocking(cleanups.foreach(_(loader))))
  }
}
