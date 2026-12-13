package app.m0.eval

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import java.io.File

/**
 * Entry point of the on-device evaluation:
 *
 *     adb shell am instrument -w -e corpus <dir> -e report <dir> [-e queries <file>] [-e previous <file>]
 *         [-e build <id>] app.m0.eval.test/app.m0.eval.EvalInstrumentation
 *
 * Defaults put everything under the test package's own external files directory, which `adb push`
 * and `adb pull` can reach: `corpus/`, `report/` and `previous.json`. scripts/run-eval.ps1 does the
 * pushing, running and pulling. The test package has its own database, so a run never touches the
 * installed app's data.
 *
 * Output is progress and counts only, never a document value.
 */
class EvalInstrumentation : Instrumentation() {

    private var args: Bundle = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        args = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        super.onStart()
        val result = Bundle()
        var resultCode = Activity.RESULT_OK
        try {
            val context = targetContext
            val home = context.getExternalFilesDir(null) ?: error("external files directory unavailable")
            val corpus = File(args.getString("corpus") ?: File(home, "corpus").path)
            val reportDir = File(args.getString("report") ?: File(home, "report").path)
            val queries = args.getString("queries")
                ?.let { name -> File(name).takeIf { it.isAbsolute } ?: File(corpus, name) }
                ?: File(corpus, "queries.json")
            val previous = File(args.getString("previous") ?: File(home, "previous.json").path)

            val report = EvalRunner(context, ::say).run(
                corpusDir = corpus,
                queriesFile = queries,
                previousFile = previous,
                build = args.getString("build").orEmpty(),
                corpusName = args.getString("corpusName") ?: corpus.name,
                keepDatabase = args.getString("keepDb") == "true"
            )

            reportDir.mkdirs()
            File(reportDir, "latest.md").writeText(report.toMarkdown(), Charsets.UTF_8)
            File(reportDir, "latest.json").writeText(report.toJson(), Charsets.UTF_8)

            say("")
            say(report.toMarkdown())
            say("M0EVAL_RESULT hardGatesPassed=${report.hardGatesPassed} thresholdsPassed=${report.thresholdsPassed}")
            result.putString("hardGatesPassed", report.hardGatesPassed.toString())
            result.putString("thresholdsPassed", report.thresholdsPassed.toString())
        } catch (failure: Throwable) {
            resultCode = Activity.RESULT_CANCELED
            // Format errors name an id or a field, never a value, so the message is safe to print.
            val message = "${failure.javaClass.simpleName}: ${failure.message.orEmpty().take(300)}"
            Log.e(TAG, message)
            say("M0EVAL_ERROR $message")
            result.putString("error", message)
        }
        finish(resultCode, result)
    }

    private fun say(line: String) {
        Log.i(TAG, line)
        sendStatus(0, Bundle().apply { putString(Instrumentation.REPORT_KEY_STREAMRESULT, line + "\n") })
    }

    private companion object {
        const val TAG = "M0Eval"
    }
}
