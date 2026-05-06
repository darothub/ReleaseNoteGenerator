package com.darothub.releasenotegenerator

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class ReleaseNoteGeneratorApplication

fun main(args: Array<String>) {
    runApplication<ReleaseNoteGeneratorApplication>(*args)
}
