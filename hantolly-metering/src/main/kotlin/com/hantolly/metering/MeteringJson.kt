package com.hantolly.metering

import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue

internal object MeteringJson {
    val mapper: ObjectMapper = jacksonObjectMapper()

    fun toJson(value: Any): String = mapper.writeValueAsString(value)

    inline fun <reified T> fromJson(json: String): T = mapper.readValue(json)
}
