package stryker4s.sbt

import stryker4s.testkit.Stryker4sSuite

class MutatedCompileOptionsTest extends Stryker4sSuite {
  test("turns off Scala 3's import suggestions, which make correct code fail to compile after an error") {
    assertEquals(MutatedCompileOptions.added("3.10.1"), Seq("-Ximport-suggestion-timeout", "0"))
    assertEquals(MutatedCompileOptions.added("3.3.7"), Seq("-Ximport-suggestion-timeout", "0"))
  }

  test("adds nothing for Scala 2, which has no such option") {
    assertEquals(MutatedCompileOptions.added("2.13.18"), Nil)
    assertEquals(MutatedCompileOptions.added("2.12.21"), Nil)
  }
}
