package stryker4s.mutation

import cats.syntax.option.*
import stryker4s.extension.TreeExtensions.AncestorsExtension

import scala.meta.*

case object If {
  def unapply(ifStatement: Term.If): Option[Term] =
    ifStatement.cond.some.filter(Condition.canBeMutated)
}

case object While {
  def unapply(whileStatement: Term.While): Option[Term] =
    whileStatement.expr.some.filter(Condition.canBeMutated)
}

case object DoWhile {
  def unapply(doStatement: Term.Do): Option[Term] =
    doStatement.expr.some.filter(Condition.canBeMutated)
}

case object ConditionalTrue extends ConditionalExpression {
  override val tree: Lit.Boolean = Lit.Boolean(true)
}

case object ConditionalFalse extends ConditionalExpression {
  override val tree: Lit.Boolean = Lit.Boolean(false)
}

private object Condition {

  /** Filter out placeholder expressions `.map(if (_) ...)`
    */
  def canBeMutated(cond: Term): Boolean =
    !cond.is[Lit.Boolean] && cond
      .collect { case p: Term.Placeholder => p }
      .forall(p => (p ne cond) && p.existsAncestorUpTo(cond)(_.is[Term.AnonymousFunction]))
}
