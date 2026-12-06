package io.github.mouse233.localsendkotlin

import android.os.Bundle
import android.text.method.LinkMovementMethod
import android.view.View
import android.widget.TextView
import androidx.core.os.ConfigurationCompat
import io.github.mouse233.localsendkotlin.settings.AppLocale
import io.github.mouse233.localsendkotlin.ui.SystemBars
import io.github.mouse233.localsendkotlin.ui.ThemeColors
import io.noties.markwon.Markwon
import org.commonmark.node.Heading
import java.io.IOException

class ChangelogActivity : LocalizedActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemBars.apply(this)
        setContentView(R.layout.activity_changelog)
        ThemeColors.apply(this)
        findViewById<View>(R.id.changelog_back_button).setOnClickListener { finish() }

        val content = findViewById<TextView>(R.id.changelog_content)
        val language = ConfigurationCompat.getLocales(resources.configuration)[0]?.language
        val file = if (language == AppLocale.CHINESE) CHINESE_CHANGELOG else ENGLISH_CHANGELOG
        val markdown = try {
            assets.open(file).bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            content.setText(R.string.changelog_unavailable)
            return
        }

        val markwon = Markwon.create(this)
        val document = markwon.parse(markdown)
        // The app bar already shows the document title.
        (document.firstChild as? Heading)?.takeIf { it.level == 1 }?.unlink()
        content.movementMethod = LinkMovementMethod.getInstance()
        markwon.setParsedMarkdown(content, markwon.render(document))
    }

    private companion object {
        const val ENGLISH_CHANGELOG = "CHANGELOG.md"
        const val CHINESE_CHANGELOG = "CHANGELOG.zh-CN.md"
    }
}
