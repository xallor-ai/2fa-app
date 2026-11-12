package com.xallor.app.account

import com.xallor.model.TokenEntry
import com.xallor.sync.*
import com.xallor.vault.VaultDocument
import java.security.MessageDigest

/** Display snapshot only: never retains a token secret, root key or owned merge plan. */
data class ReviewUi(val id: String, val revision: Long, val fields: List<ReviewField>,
    val duplicates: List<ReviewDuplicate>, val ready: Boolean) {
    override fun toString() = "ReviewUi([REDACTED])"
}
data class ReviewField(val key: MergeKey, val title: String, val local: String, val remote: String,
    val secretChanged: Boolean, val allowsBoth: Boolean, val selected: MergeChoice?) {
    override fun toString() = "ReviewField([REDACTED])"
}
data class ReviewDuplicate(val key: MergeCollision, val candidates: List<Pair<String,String>>, val selected: CollisionChoice?) {
    override fun toString() = "ReviewDuplicate([REDACTED])"
}

internal fun reviewUi(review: MergeReview): ReviewUi = review.copySide(MergeSide.LOCAL).use { local ->
    review.copySide(MergeSide.REMOTE).use { remote ->
        val left=ReviewSide(local.vault); val right=ReviewSide(remote.vault)
        val fields=review.conflicts.map { conflict ->
            val key=conflict.key
            val l=left.tokens[key.id]; val r=right.tokens[key.id]
            ReviewField(key,when(key.kind) {
                MergeKind.TOKEN -> l?.issuer?.ifBlank { null } ?: r?.issuer?.ifBlank { null } ?: "令牌"
                MergeKind.GROUP -> "分组"
                MergeKind.EXTENSION -> "扩展：${key.id.take(160)}"
            },left.describe(key),right.describe(key),key.kind==MergeKind.TOKEN && l!=null && r!=null &&
                !l.secret.useBytes { a -> r.secret.useBytes { b -> MessageDigest.isEqual(a,b) } },
                conflict.allowsBoth,review.choices[key])
        }
        val duplicates=if(review.choices.size==fields.size) review.copyCandidates().use { candidates ->
            val side=ReviewSide(candidates)
            review.collisions.map { collision -> ReviewDuplicate(collision,collision.ids.sorted().map { id ->
                id to side.describe(MergeKey(if(collision.kind==CollisionKind.CREDENTIAL) MergeKind.TOKEN else MergeKind.GROUP,id))
            },review.collisionChoices[collision]) }
        } else emptyList()
        ReviewUi(review.id,review.revision,fields,duplicates,review.ready)
    }
}
private class ReviewSide(private val doc: VaultDocument) {
    val tokens=doc.entries.associateBy { it.id }
    private val groups=doc.groups.associateBy { it.id }
    fun describe(key: MergeKey): String = when(key.kind) {
        MergeKind.TOKEN -> tokens[key.id]?.let(::token) ?: "已删除或不存在"
        MergeKind.GROUP -> groups[key.id]?.let { "名称：${it.name}\n顺序：${it.order}" } ?: "已删除或不存在"
        MergeKind.EXTENSION -> doc.extensions[key.id]?.toString()?.let {
            if(it.length>2000) it.take(2000)+"\n…（预览已截断，选择将保留完整数据）" else it
        } ?: "已删除或不存在"
    }
    private fun token(t: TokenEntry) = "服务：${t.issuer.ifBlank { "未命名" }}\n账号：${t.accountLabel}\n名称：${t.displayAccount}\n分组：${t.groupId?.let { groups[it]?.name } ?: "未分组"}\n${t.parameters.algorithm.name} · ${t.parameters.digits} 位 · ${t.parameters.periodSeconds} 秒\n图标：${t.iconId ?: "自动"}"
}
