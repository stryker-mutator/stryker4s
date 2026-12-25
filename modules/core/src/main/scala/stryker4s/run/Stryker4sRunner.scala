package stryker4s.run

import cats.data.NonEmptyList
import cats.effect.{IO, Resource}
import fs2.io.file.Path
import stryker4s.Stryker4s
import stryker4s.config.*
import stryker4s.config.source.ConfigSource
import stryker4s.files.*
import stryker4s.log.{Logger, SttpLogWrapper}
import stryker4s.model.CompilerErrMsg
import stryker4s.mutants.findmutants.{MutantFinder, MutantMatcherImpl}
import stryker4s.mutants.tree.{InstrumenterOptions, MutantCollector, MutantInstrumenter}
import stryker4s.mutants.{Mutator, TreeTraverserImpl}
import stryker4s.report.*
import stryker4s.report.dashboard.DashboardConfigProvider
import stryker4s.run.threshold.{ScoreStatus, SuccessStatus}
import sttp.client4.Backend
import sttp.client4.httpclient.fs2.HttpClientFs2Backend
import sttp.client4.logging.{LogConfig, LoggingBackend}
import sttp.model.HeaderNames

abstract class Stryker4sRunner(implicit log: Logger) {
  def run(): IO[ScoreStatus] =
    ConfigLoader.loadAll[IO](extraConfigSources).flatMap { implicit config =>
      config.showHelpMessage match {
        case Some(helpMessage) => IO(log.info(helpMessage)).as(SuccessStatus)
        case None              => executeStryker
      }
    }

  private def executeStryker(implicit config: Config): IO[ScoreStatus] = {
    val createTestRunnerPool = (path: Path) => resolveTestRunnerPool(path)
    val reporter = new AggregateReporter(resolveReporters())

    val instrumenter = new MutantInstrumenter(instrumenterOptions)

    val stryker4s = new Stryker4s(
      GlobFileResolver.forMutate(),
      new Mutator(
        new MutantFinder(),
        new MutantCollector(new TreeTraverserImpl(), new MutantMatcherImpl()),
        instrumenter
      ),
      new MutantRunner(
        createTestRunnerPool,
        GlobFileResolver.forFiles(),
        RollbackHandler(instrumenter),
        reporter
      ),
      reporter
    )

    stryker4s.run()
  }

  private def resolveReporters()(implicit config: Config): List[Reporter] =
    config.reporters.toList.map {
      case Console   => new ConsoleReporter()
      case Html      => new HtmlReporter(new DiskFileIO(), new DesktopFileIO())
      case Json      => new JsonReporter(new DiskFileIO())
      case Dashboard =>
        implicit val httpBackend: Resource[IO, Backend[IO]] =
          // Catch if the user runs the dashboard on Java <11
          try
            HttpClientFs2Backend
              .resource[IO]()
              .map(
                LoggingBackend(
                  _,
                  new SttpLogWrapper(),
                  LogConfig(
                    logResponseBody = true,
                    sensitiveHeaders = HeaderNames.SensitiveHeaders + "X-Api-Key"
                  )
                )
              )
          catch {
            case e: BootstrapMethodError =>
              // Wrap in a UnsupportedOperationException because BootstrapMethodError will not be caught
              Resource.raiseError[IO, Nothing, Throwable](
                new UnsupportedOperationException(
                  "Could not send results to dashboard. The dashboard reporter only supports JDK 11 or above. If you are running on a lower Java version please upgrade or disable the dashboard reporter.",
                  e
                )
              )
          }
        new DashboardReporter(DashboardConfigProvider[IO]())
    }

  def resolveTestRunners(tmpDir: Path)(implicit
      config: Config
  ): Either[NonEmptyList[CompilerErrMsg], NonEmptyList[Resource[IO, stryker4s.run.TestRunner]]]

  /** The pool of test runners the mutants run on. Override it to do work around all test runners: before the first one
    * starts and after the last one stopped.
    */
  def resolveTestRunnerPool(tmpDir: Path)(implicit
      config: Config
  ): Either[NonEmptyList[CompilerErrMsg], Resource[IO, TestRunnerPool]] =
    resolveTestRunners(tmpDir).map(ResourcePool(_))

  def instrumenterOptions(implicit config: Config): InstrumenterOptions

  def extraConfigSources: List[ConfigSource[IO]]
}
