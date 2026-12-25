scalaVersion := "2.12.21"

libraryDependencies += "org.scalameta" %% "munit" % "1.3.7" % Test

strykerDebugLogTestRunnerStdout := true
stryker / logLevel := Level.Debug

// Reproduce https://github.com/stryker-mutator/stryker4s/issues/726
(Compile / scalaSource) := baseDirectory.value / "src" / "main" / "scala"
(Compile / javaSource) := baseDirectory.value / "src" / "main" / "scala"

// Tests.Setup and Tests.Cleanup run in the sbt JVM around the test runners. SetupHookTest needs the setup's file and the
// scripted `test` checks for the cleanup's
Test / testOptions ++= {
  val setupRan = baseDirectory.value / "target" / "setup-ran"
  val cleanupRan = baseDirectory.value / "target" / "cleanup-ran"
  Seq(Tests.Setup(() => IO.write(setupRan, "yes")), Tests.Cleanup(() => IO.write(cleanupRan, "yes")))
}
