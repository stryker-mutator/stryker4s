package stryker4s.model

import sbt.testing.Framework as SbtFramework
import sbt.{TestDefinition as SbtTestDefinition, TestFramework as SbtTestFramework, TestOption, Tests}
import stryker4s.sbt.PluginCompat
import stryker4s.testrunner.api.*

object TestInterfaceMapper extends TestInterfaceMapper

trait TestInterfaceMapper {
  def toApiTestGroups(
      frameworks: Map[SbtTestFramework, SbtFramework],
      sbtTestGroups: Seq[Tests.Group],
      testOptions: Seq[TestOption]
  ): Seq[TestGroup] = {
    val mapped = testMap(frameworks.values.toSeq, sbtTestGroups.flatMap(_.tests))
    mapped.map { case (framework, tests) =>
      val taskDefs: Seq[TaskDefinition] = tests.map(toTaskDefinition).toSeq
      TestGroup(framework.getClass.getName(), taskDefs, RunnerOptions(arguments(frameworks, framework, testOptions)))
    }.toSeq
  }

  /** The `Tests.Argument`s of `testOptions` for this framework, in order: those without a framework apply to every
    * framework, as in sbt's own test run
    */
  private def arguments(
      frameworks: Map[SbtTestFramework, SbtFramework],
      framework: SbtFramework,
      testOptions: Seq[TestOption]
  ): Seq[String] =
    testOptions.flatMap {
      case Tests.Argument(None, args)                                               => args
      case Tests.Argument(Some(tf), args) if frameworks.get(tf).contains(framework) => args
      case _                                                                        => Nil
    }

  /** From https://github.com/sbt/sbt/blob/develop/testing/src/main/scala/sbt/TestFramework.scala
    */
  private def testMap(
      frameworks: Seq[SbtFramework],
      tests: Seq[SbtTestDefinition]
  ): Map[SbtFramework, Set[SbtTestDefinition]] = {
    import scala.collection.mutable.{HashMap, HashSet, Set}
    val map = new HashMap[SbtFramework, Set[SbtTestDefinition]]
    def assignTest(test: SbtTestDefinition): Unit = {
      def isTestForFramework(framework: SbtFramework) =
        SbtTestFramework.getFingerprints(framework).exists { t =>
          SbtTestFramework.matches(t, test.fingerprint)
        }
      for (framework <- frameworks.find(isTestForFramework))
        map.getOrElseUpdate(framework, new HashSet[SbtTestDefinition]) += test
    }
    if (frameworks.nonEmpty)
      for (test <- tests) assignTest(test)
    PluginCompat.mapValues(map)(_.toSet)
  }

  private def toTaskDefinition(td: SbtTestDefinition): TaskDefinition = {
    val fingerprint = toFingerprint(td.fingerprint)
    val selectors = td.selectors.map(toSelector).toSeq
    TaskDefinition(td.name, fingerprint, td.explicitlySpecified, selectors)
  }

  private def toFingerprint(fp: sbt.testing.Fingerprint): Fingerprint =
    fp match {
      case a: sbt.testing.AnnotatedFingerprint => AnnotatedFingerprint(a.isModule(), a.annotationName())
      case s: sbt.testing.SubclassFingerprint  =>
        SubclassFingerprint(s.isModule(), s.superclassName(), s.requireNoArgConstructor())
      case other: sbt.testing.Fingerprint => throw new IllegalArgumentException(s"Unknown fingerprint type: $other")
    }

  private def toSelector(s: sbt.testing.Selector): Selector =
    s match {
      case a: sbt.testing.NestedSuiteSelector  => NestedSuiteSelector(a.suiteId())
      case a: sbt.testing.NestedTestSelector   => NestedTestSelector(a.suiteId(), a.testName())
      case _: sbt.testing.SuiteSelector        => SuiteSelector()
      case a: sbt.testing.TestSelector         => TestSelector(a.testName())
      case a: sbt.testing.TestWildcardSelector => TestWildcardSelector(a.testWildcard())
      case other: sbt.testing.Selector         => throw new IllegalArgumentException(s"Unknown selector type: $other")
    }
}
