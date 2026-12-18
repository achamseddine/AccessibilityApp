package org.signview.tv

/** Sample meeting lines in the three languages, for trying the app without a meeting. */
object DemoScript {
    data class Line(val text: String, val locale: String)

    val lines = listOf(
        Line("Hello everyone, welcome to our weekly meeting.", "en-US"),
        Line("Bonjour à tous. Commençons la réunion avec le projet de Karim.", "fr-FR"),
        Line("هل لديكم أي سؤال حول الاجتماع؟", "ar-LB"),
        Line("Thank you all, good work today.", "en-US"),
    )
}
