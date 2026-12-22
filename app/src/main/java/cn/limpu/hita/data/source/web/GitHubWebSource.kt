package cn.limpu.hita.data.source.web

import android.content.Context
import com.limpu.component.web.BaseWebSource
import cn.limpu.hita.data.model.GitHubRelease
import cn.limpu.hita.data.source.web.service.GitHubService

class GitHubWebSource(context: Context) : BaseWebSource<GitHubService>(
    context,
    baseUrl = "https://api.github.com/"
) {
    override fun getServiceClass(): Class<GitHubService> {
        return GitHubService::class.java
    }

    suspend fun listReleases(): List<GitHubRelease> =
        service.listReleases("HIT-A", "HITA_Android")
}
