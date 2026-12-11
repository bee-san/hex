package ly.anoma.hex.speech

/** Labs › Output › Style for each app: a keyboard dictation into a chat app is written Casual and one into a work app
 * Polished, while the Hex menu's style is Polished or Casual. Notes and Verbatim are deliberate and kept everywhere,
 * and an app on neither list keeps the chosen style. Only the keyboard knows the app it types into, so Quick Settings,
 * apps' speech requests and the speech recognizer keep the chosen style. The lists are fixed package names; nothing
 * about the app is saved. */
internal object AppStyles {
    /** Chat apps, written as texting. */
    val casual = setOf(
        "com.whatsapp", "com.whatsapp.w4b", // WhatsApp, WhatsApp Business
        "org.telegram.messenger", "org.thoughtcrime.securesms", // Telegram, Signal
        "com.facebook.orca", "com.instagram.android", "com.snapchat.android", // Messenger, Instagram, Snapchat
        "com.google.android.apps.messaging", "com.samsung.android.messaging", // Google Messages, Samsung Messages
        "com.discord", "com.viber.voip", "jp.naver.line.android", "com.tencent.mm", // Discord, Viber, LINE, WeChat
    )
    /** Work apps, written in full sentences. */
    val polished = setOf(
        "com.linkedin.android",
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", // Gmail, Outlook, Samsung Email
        "ch.protonmail.android", // Proton Mail
        "com.Slack", "com.microsoft.teams", // Slack, Teams
        "com.google.android.apps.docs.editors.docs", "com.microsoft.office.word", // Google Docs, Word
    )

    /** The style a dictation into [app] is written in: [chosen] unless the lab is [on], [chosen] is Polished or
     * Casual, and [app] is on a list. */
    fun styleFor(chosen: Style, app: String?, on: Boolean): Style = when {
        !on || app == null || (chosen != Style.Polished && chosen != Style.Casual) -> chosen
        app in casual -> Style.Casual
        app in polished -> Style.Polished
        else -> chosen
    }
}
