package com.darothub.releasenotegenerator.github

import com.darothub.releasenotegenerator.model.CommitInfo
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

private const val MAX_COMMITS = 200
private const val GITHUB_API = "https://api.github.com"

@Component
class GitHubCommitFetcher(
    @Value("\${github.token}") private val githubToken: String
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client = RestClient.builder()
        .baseUrl(GITHUB_API)
        .defaultHeader("Authorization", "Bearer $githubToken")
        .defaultHeader("Accept", "application/vnd.github+json")
        .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
        .build()

    fun fetchCommits(repo: String, fromRef: String, toRef: String): List<CommitInfo> {
        log.info("Fetching commits for {} {} → {}", repo, fromRef, toRef)

        val (owner, name) = repo.split("/", limit = 2)
        val response = client.get()
            .uri("/repos/{owner}/{name}/compare/{base}...{head}", owner, name, fromRef, toRef)
            .retrieve()
            .body(CompareResponse::class.java)
            ?: return emptyList()

        if ((response.totalCommits ?: 0) > MAX_COMMITS) {
            log.warn("Repo {} has {} commits in range, capping at {}", repo, response.totalCommits, MAX_COMMITS)
        }

        return (response.commits ?: emptyList()).take(MAX_COMMITS).map { c ->
            CommitInfo(
                sha = c.sha ?: "",
                message = c.commit?.message ?: "",
                author = c.commit?.author?.name ?: "unknown",
                date = c.commit?.author?.date ?: ""
            )
        }.also { log.info("Fetched {} commits for {}", it.size, repo) }
    }
}

// GitHub Compare API response shapes

@JsonIgnoreProperties(ignoreUnknown = true)
private data class CompareResponse(
    val commits: List<GHCommit>? = null,
    @JsonProperty("total_commits") val totalCommits: Int? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GHCommit(
    val sha: String? = null,
    val commit: GHCommitDetail? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GHCommitDetail(
    val message: String? = null,
    val author: GHAuthor? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
private data class GHAuthor(
    val name: String? = null,
    val date: String? = null
)
