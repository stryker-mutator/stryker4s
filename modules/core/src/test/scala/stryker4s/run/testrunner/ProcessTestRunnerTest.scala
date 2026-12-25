package stryker4s.run.testrunner

import cats.effect.IO
import fs2.io.file.Path
import fs2.text.utf8
import stryker4s.config.Config
import stryker4s.testkit.Stryker4sIOSuite

class ProcessTestRunnerTest extends Stryker4sIOSuite {

  implicit val config: Config = Config.default

  val javaBin = (Path(sys.props("java.home")) / "bin" / "java").toString

  test("testRunnerProcess starts the process with the given environment variables") {
    // The JVM announces JAVA_TOOL_OPTIONS on stderr when it finds it in its environment
    val envVars = Map("JAVA_TOOL_OPTIONS" -> "-Dstryker4s.env-check=true")

    ProcessTestRunner
      .testRunnerProcess(javaBin, List("-version"), envVars)
      .spawn[IO]
      .use(_.stderr.through(utf8.decode).compile.string)
      .asserting(stderr => assert(stderr.contains("Picked up JAVA_TOOL_OPTIONS: -Dstryker4s.env-check=true"), stderr))
  }
}
