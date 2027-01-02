package ly.anoma.hex.keyboard.japanese

import android.content.Context

/** The phone's composer: Google's Mozc, started once per process (in the background from [warm]), and its sessions. */
internal class MozcComposer(context: Context) : JapaneseComposer {
    private val app = context.applicationContext

    override fun warm() = Mozc.warm(app)

    override fun open(): JapaneseEngine? = Mozc.open(app)

    override val problem: JapaneseProblem?
        get() = when {
            Mozc.failure != null -> JapaneseProblem.Unavailable(Mozc.failure!!.words)
            Mozc.started == true && !Mozc.dictionaryLoaded -> JapaneseProblem.Dictionary
            else -> null
        }
}
