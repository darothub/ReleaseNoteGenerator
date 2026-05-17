package com.darothub.releasenotegenerator.optimization

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * Phase 6 — Optimization 1: Model routing.
 *
 * Selects the cheapest model that is still appropriate for the request.
 *
 * Rule:
 *   ≤ threshold commits  →  claude-haiku-4-5   (~4x cheaper than Sonnet)
 *   >  threshold commits  →  claude-sonnet-4-5  (full quality for large, complex diffs)
 *
 * Pricing at time of implementation (per 1M tokens):
 *   Sonnet  $3.00 in / $15.00 out
 *   Haiku   $0.80 in / $4.00  out
 *
 * Why the threshold matters:
 *   Small repos (≤25 commits) are typically patch releases — bug fixes, docs,
 *   minor features.  Haiku handles these well.  Large repos (spring-boot with
 *   200 commits) benefit from Sonnet's stronger reasoning to group and
 *   prioritise changes correctly.
 *
 * Override per-environment:
 *   app.model.routing.enabled=false         → always use app.model (default sonnet)
 *   app.model.routing.small-repo-threshold=N → adjust the cutoff
 */
@Component
class ModelRouter(
    @Value("\${app.model.routing.enabled:true}")          val enabled: Boolean,
    @Value("\${app.model.routing.small-repo-threshold:25}") val threshold: Int,
    @Value("\${app.model:claude-sonnet-4-5}")              val defaultModel: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val CHEAP_MODEL = "claude-haiku-4-5"
    }

    fun selectModel(commitCount: Int): String {
        if (!enabled) return defaultModel
        val model = if (commitCount <= threshold) CHEAP_MODEL else defaultModel
        log.debug("ModelRouter: {} commits → {}", commitCount, model)
        return model
    }

    fun isCheapModel(model: String) = model == CHEAP_MODEL
}
