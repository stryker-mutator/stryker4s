package stryker4s.sbt

import cats.effect.IO
import sbt.Tests
import stryker4s.testkit.Stryker4sIOSuite

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

class TestHooksTest extends Stryker4sIOSuite {

  test("runs every Tests.Setup before the tests and every Tests.Cleanup after them") {
    val events = new ConcurrentLinkedQueue[String]()
    val options = Seq(
      Tests.Setup(() => { events.add("setup 1"); () }),
      Tests.Argument("-v"),
      Tests.Cleanup(() => { events.add("cleanup"); () }),
      Tests.Setup(() => { events.add("setup 2"); () })
    )

    TestHooks(options).use(_ => IO(events.add("tests"))) *>
      IO(
        assertEquals(
          events.asScala.toList,
          List("setup 1", "setup 2", "tests", "cleanup")
        )
      )
  }

  test("runs no Tests.Cleanup when a Tests.Setup fails, as sbt does") {
    val events = new ConcurrentLinkedQueue[String]()
    val options = Seq(
      Tests.Setup(() => throw new IllegalStateException("setup failed")),
      Tests.Cleanup(() => { events.add("cleanup"); () })
    )

    TestHooks(options).use(_ => IO(events.add("tests"))).attempt.map { result =>
      assertEquals(result.left.map(_.getMessage), Left("setup failed"))
      assertEquals(events.asScala.toList, Nil)
    }
  }
}
