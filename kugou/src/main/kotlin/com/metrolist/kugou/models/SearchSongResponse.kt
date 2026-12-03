package com.metrolist.kugou.models

import kotlinx.serialization.Serializable

@Serializable
data class SearchSongResponse(
    val status: Int,
    val errcode: Int,
    val error: String,
    val data: Data,
) {
    @Serializable
    data class Data(
        val info: List<Info>,
    ) {
        @Serializable
        data class Info(
            val duration: Int,
            val hash: String,
            // Returned by Kugou's song search but previously ignored. Used to
            // verify a result is really the requested song before trusting its
            // lyrics; defaults keep parsing safe if the fields are ever absent.
            val songname: String = "",
            val singername: String = "",
        )
    }
}
