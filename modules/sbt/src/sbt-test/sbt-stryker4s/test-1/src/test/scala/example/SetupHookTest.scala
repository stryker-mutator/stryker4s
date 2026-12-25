package example

class SetupHookTest extends munit.FunSuite {
  test("runs after the project's Tests.Setup") {
    assert(new java.io.File("target/setup-ran").exists())
  }
}
