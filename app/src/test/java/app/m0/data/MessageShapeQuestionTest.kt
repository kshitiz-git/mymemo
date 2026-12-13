package app.m0.data

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A plain statement must not count as a question, or the sentence-shape auto-save never fires for
 * the messages it exists for ("my PAN is ...").
 */
class MessageShapeQuestionTest {

    @Test
    fun statementsWithAnAuxiliaryInTheMiddleAreNotQuestions() {
        listOf(
            "my PAN is ABCDE1234F",
            "the meeting is on friday",
            "my wifi password is blue42tiger",
            "mera GSTIN 27AAPFU0939F1ZV hai",
            "the flights are booked for monday"
        ).forEach { assertFalse(MessageShape.isQuestion(it), "'$it' is a statement") }
    }

    @Test
    fun aWordThatMerelyContainsAQuestionWordIsNotMatched() {
        // "island" starts with "is" and "whatsapp" with "what"; whole words only.
        assertFalse(MessageShape.isQuestion("the island trip is on friday"))
        assertFalse(MessageShape.isQuestion("whatsapp backup code is 4821"))
        assertFalse(MessageShape.isQuestion("my dosage is two tablets"))
    }

    @Test
    fun aLeadingAuxiliaryOrRequestVerbMakesAQuestion() {
        listOf(
            "is my PAN saved",
            "are my tickets in the folder",
            "can you find the lease",
            "does the invoice mention GST",
            "tell me my GST",
            "show my passport number",
            "find the electricity bill",
            "check my last payment"
        ).forEach { assertTrue(MessageShape.isQuestion(it), "'$it' is a question") }
    }

    @Test
    fun aLeadingWhWordMakesAQuestionWithoutAQuestionMark() {
        listOf("what is my name", "where is my passport", "who is my landlord", "how much was the rent")
            .forEach { assertTrue(MessageShape.isQuestion(it), "'$it' is a question") }
    }

    @Test
    fun aQuestionMarkAlwaysMakesAQuestion() {
        assertTrue(MessageShape.isQuestion("my PAN is ABCDE1234F?"))
        assertTrue(MessageShape.isQuestion("the meeting is when?"))
    }

    @Test
    fun hinglishMarkersCountAnywhereAsWholeWords() {
        listOf(
            "mera naam kya hai",
            "meri gaadi ka number kitna hai",
            "passport kahan hai",
            "mujhe batao mera PAN",
            "bill kab bharna hai"
        ).forEach { assertTrue(MessageShape.isQuestion(it), "'$it' is a question") }
        // Not a whole word.
        assertFalse(MessageShape.isQuestion("kyaari mein tamatar hai"))
    }

    @Test
    fun emptyAndPunctuationOnlyTextIsNotAQuestion() {
        assertFalse(MessageShape.isQuestion(""))
        assertFalse(MessageShape.isQuestion("   "))
        assertFalse(MessageShape.isQuestion("..."))
    }
}
