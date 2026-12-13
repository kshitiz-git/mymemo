package app.m0.debug

import android.content.Context
import app.m0.core.domain.model.AnswerPayload

/**
 * The evaluation copy of M0 (`app.m0.personal.eval`, build type `eval`) is a separate app with its
 * own empty database, filled only with the made-up corpus in `eval/synthetic`. Answer text may be
 * logged there and nowhere else: the owner's own app never logs a question or an answer.
 */
internal fun isEvalApp(context: Context): Boolean = context.packageName.endsWith(".eval")

/** What kind of answer it was and its text, for scoring against `eval/synthetic/questions.json`. */
internal fun AnswerPayload.kindAndText(): Pair<String, String> = when (this) {
    is AnswerPayload.Grounded -> (if (foundInFiles) "grounded" else "grounded-not-found") to answer
    is AnswerPayload.Found -> "found" to "$entityLabel: $value"
    is AnswerPayload.Ambiguous -> "ambiguous" to "$entityLabel: $primaryValue (+${totalValuesCount - 1} more)"
    is AnswerPayload.NotFound -> "not-found" to "not found: $suggestedEntityName"
    is AnswerPayload.Conversation -> "conversation" to message
    is AnswerPayload.SavedMemory -> "saved-memory" to snippet
    is AnswerPayload.Error -> "error" to errorMessage
    AnswerPayload.VagueThinking -> "thinking" to ""
}
