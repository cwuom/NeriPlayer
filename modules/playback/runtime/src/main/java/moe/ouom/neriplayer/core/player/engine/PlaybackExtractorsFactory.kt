@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import android.net.Uri
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import moe.ouom.neriplayer.core.player.engine.ape.ApeExtractor

/** Media3 能读的格式，再加上 APE */
internal class PlaybackExtractorsFactory : ExtractorsFactory {
    private val standard = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)

    override fun createExtractors(): Array<Extractor> = arrayOf(*standard.createExtractors(), ApeExtractor())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf(*standard.createExtractors(uri, responseHeaders), ApeExtractor())
}
