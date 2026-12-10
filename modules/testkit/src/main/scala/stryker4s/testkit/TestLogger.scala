package stryker4s.testkit

import fansi.Str
import stryker4s.log.{Level, Logger}

import java.util.concurrent.atomic.AtomicReference

protected[testkit] class TestLogger(printLogs: Boolean) extends Logger {

  /** Atomic, because code under test may log from several threads at once (e.g. `parTraverse`) */
  private val eventsRef = new AtomicReference(Vector.empty[(Level, String)])
  private def events: Vector[(Level, String)] = eventsRef.get()

  def findEvent(msg: String): Option[(Level, String)] = events.find(_._2.contains(msg))

  /** `findEvent`, but ignoring color codes */
  def findEventPlainText(msg: String): Option[(Level, String)] = events.find { case (_, event) =>
    Str(event).plainText.contains(Str(msg).plainText)
  }

  def clear(): Unit = eventsRef.set(Vector.empty)

  override def log(level: Level, msg: => String): Unit = addToLogs(level, msg)

  override def log(level: Level, msg: => String, e: => Throwable): Unit =
    addToLogs(level, s"$msg, ${e.toString()}")

  def printAllLogs(): Unit = {
    events.foreach { case (level, msg) => printLog(level, msg) }
  }

  private def addToLogs(level: Level, msg: => String): Unit = {
    val message = msg
    if (printLogs) printLog(level, message)
    val _ = eventsRef.getAndUpdate(_ :+ ((level, message)))
  }

  private def printLog(level: Level, msg: => String): Unit = {
    println(s"[${level.toString().toUpperCase().padTo(5, ' ')}]: $msg")
  }

  // Always log with colors so we can test for color codes
  override lazy val colorEnabled = true

}
