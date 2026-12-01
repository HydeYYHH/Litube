package com.hhst.youtubelite.player.surface

import com.hhst.youtubelite.core.PreferenceStore
import kotlinx.serialization.Serializable

class MiniPlayerStore(
    private val kv: PreferenceStore,
) {
    @Serializable
    data class State(
        val widthDp: Int,
        val translationXDp: Float,
        val translationYDp: Float,
        val corner: String? = null,
    )

    fun load(): State = State(
        widthDp = kv.getInt(KEY_WIDTH_DP, 0),
        translationXDp = kv.getFloat(KEY_TX_DP, 0f),
        translationYDp = kv.getFloat(KEY_TY_DP, 0f),
        corner = kv.readString(KEY_CORNER),
    )

    fun save(widthDp: Int, translationXDp: Float, translationYDp: Float, corner: MiniPlayerLayout.Corner? = null) {
        kv.putInt(KEY_WIDTH_DP, widthDp)
        kv.putFloat(KEY_TX_DP, translationXDp)
        kv.putFloat(KEY_TY_DP, translationYDp)
        if (corner == null) kv.remove(KEY_CORNER) else kv.putString(KEY_CORNER, corner.name)
    }

    private companion object {
        const val KEY_WIDTH_DP = "mini_player_width_dp"
        const val KEY_TX_DP = "mini_player_translation_x_dp"
        const val KEY_TY_DP = "mini_player_translation_y_dp"
        const val KEY_CORNER = "mini_player_corner"
    }
}
