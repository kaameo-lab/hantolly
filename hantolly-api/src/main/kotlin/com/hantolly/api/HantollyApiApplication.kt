// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.api

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class HantollyApiApplication

fun main(args: Array<String>) {
    runApplication<HantollyApiApplication>(*args)
}
