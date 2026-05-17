package com.darothub.releasenotegenerator

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.cache.annotation.EnableCaching

@SpringBootApplication
@EnableCaching
class ReleaseNoteGeneratorApplication

fun main(args: Array<String>) {
    runApplication<ReleaseNoteGeneratorApplication>(*args)
}
