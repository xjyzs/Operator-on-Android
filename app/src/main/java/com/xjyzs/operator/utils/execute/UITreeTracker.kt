package com.xjyzs.operator.utils.execute

import kotlin.math.abs
import kotlin.math.hypot

enum class UIMode {
    AUTO, DIFF, FULL, NONE;

    val label: String get() = name.lowercase()
}

data class FormattedLayout(val text: String, val mode: UIMode)

data class UIElement(
    val type: String,
    val label: String,
    val flags: String,
    val idHint: String,
    val nx: Int,
    val ny: Int,
    val nLeft: Int,
    val nTop: Int,
    val nRight: Int,
    val nBottom: Int,
    val interactive: Boolean,
    val isOut: Boolean = false,
    val rendered: String,
    val resId: String = "",
    val className: String = "",
    val treePath: String = "",
    val inScroll: Boolean = false,
    val scrollContainerId: String = "",
    val rowKey: String = "",
    val uniqueId: String = ""
) {
    val nWidth: Int get() = (nRight - nLeft).coerceAtLeast(0)
    val nHeight: Int get() = (nBottom - nTop).coerceAtLeast(0)
    val nArea: Long get() = nWidth.toLong() * nHeight
    val effectiveResId: String get() = resId.ifEmpty { idHint }
    val parentPath: String get() = treePath.substringBeforeLast('/', "")
}

data class CapturedLayout(
    val elements: List<UIElement>, val accessibilityReadable: Boolean, val errorText: String? = null
)

data class TrackedElement(
    val id: Int?, val el: UIElement
)

data class ResolvedNode(
    val nx: Int, val ny: Int, val label: String, val text: String
)

class UITreeTracker {
    private var prevElements: List<TrackedElement> = emptyList()
    private var prevById: Map<Int, TrackedElement> = emptyMap()
    private val retiredByPackage = HashMap<String, LinkedHashMap<Int, UIElement>>()
    private var prevPackage: String? = null
    private var nextId: Int = 0
    private var hasBaseline: Boolean = false
    private var emittedElements: List<TrackedElement> = emptyList()
    private var emittedPackage: String? = null
    private var hasEmittedBaseline: Boolean = false
    private var needsEmittedRematch: Boolean = false

    @Synchronized
    fun reset() {
        prevElements = emptyList()
        prevById = emptyMap()
        retiredByPackage.clear()
        prevPackage = null
        nextId = 0
        hasBaseline = false
        emittedElements = emptyList()
        emittedPackage = null
        hasEmittedBaseline = false
        needsEmittedRematch = false
    }

    @Synchronized
    fun resolveTargetDetail(targetId: Int): ResolvedNode? {
        return prevById[targetId]?.el?.let {
            val preview = if (it.label.length > 15) "${it.label.take(14)}..." else it.label
            ResolvedNode(it.nx, it.ny, preview, it.label)
        }
    }

    /**
     * id 是否可能被 tracker 在当前屏幕解析到：
     * 当前追踪中（prevById），或存于当前包的 retired 缓存
     */
    @Synchronized
    fun isKnownId(id: Int, packageName: String): Boolean {
        if (prevPackage == packageName && prevById.containsKey(id)) return true
        return retiredByPackage[packageName]?.containsKey(id) == true
    }

    @Synchronized
    fun findTargetId(query: String, exact: Boolean = false): Int? =
        findTargetIds(query, exact).firstOrNull()

    @Synchronized
    fun findTargetIds(query: String, exact: Boolean = false): List<Int> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val qNoHash = q.removePrefix("#")
        val hasHashPrefix = q.startsWith("#")

        val matches = ArrayList<Pair<Int, Int>>()
        for ((id, el) in prevElements) {
            val id = id ?: continue
            val segments = splitExactLabelSegments(el.label)
            val tier = if (exact) {
                when {
                    el.label == q -> 6
                    el.label.equals(q, ignoreCase = true) -> 5
                    segments.any { it == q } -> 4
                    segments.any { it.equals(q, ignoreCase = true) } -> 3
                    hasHashPrefix && qNoHash.isNotEmpty() && el.idHint.equals(
                        qNoHash, ignoreCase = true
                    ) -> 2

                    else -> 0
                }
            } else {
                when {
                    el.label == q -> 8
                    el.label.equals(q, ignoreCase = true) -> 7
                    segments.any { it == q } -> 6
                    segments.any { it.equals(q, ignoreCase = true) } -> 5
                    el.idHint.isNotEmpty() && el.idHint.equals(qNoHash, ignoreCase = true) -> 4
                    el.label.contains(q, ignoreCase = true) -> 3
                    el.idHint.isNotEmpty() && el.idHint.contains(qNoHash, ignoreCase = true) -> 2
                    el.rendered.contains(q, ignoreCase = true) -> 1
                    else -> 0
                }
            }
            if (tier == 0) continue
            val score = tier * 2 + if (el.interactive) 1 else 0
            matches.add(id to score)
        }
        if (matches.size > 1) {
            matches.sortByDescending { it.second }
        }
        return matches.map { it.first }
    }

    private fun splitExactLabelSegments(label: String): List<String> {
        if (label.isEmpty()) return emptyList()
        val segments = LinkedHashSet<String>()
        for (part in label.split(EXACT_SEGMENT_OUTER_SPLIT)) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            segments.add(trimmed)
            for (wsPart in trimmed.split(EXACT_WHITESPACE_SPLIT)) {
                if (wsPart.isNotEmpty()) segments.add(wsPart)
            }
        }
        return segments.toList()
    }

    private fun hasScrollArrows(flags: String): Boolean =
        flags.any { it == '↑' || it == '↓' || it == '←' || it == '→' }

    private fun shouldAssignId(el: UIElement): Boolean =
        !el.isOut && el.type != "Scroll" && !(el.type != "Edit" && hasScrollArrows(el.flags))

    private fun formatLine(id: Int?, rendered: String): String =
        if (id != null) "$id $rendered" else rendered

    @Synchronized
    fun refresh(captured: CapturedLayout, packageName: String) {
        if (captured.errorText != null) return
        assignTrackedElements(captured.elements, packageName)
        needsEmittedRematch = true
    }

    @Synchronized
    fun format(captured: CapturedLayout, packageName: String, mode: UIMode): FormattedLayout {
        if (mode == UIMode.NONE) return FormattedLayout("", mode)
        if (captured.errorText != null) return FormattedLayout(captured.errorText, mode)

        val curr = captured.elements
        val prevEmitted = emittedElements
        val prevEmittedPkg = emittedPackage
        val hadEmitted = hasEmittedBaseline
        val wasRefreshedSinceEmit = needsEmittedRematch

        val [newTracked, directMatchCurrToPrev] = assignTrackedElements(curr, packageName)

        emittedElements = newTracked
        emittedPackage = packageName
        hasEmittedBaseline = true
        needsEmittedRematch = false

        if (!hadEmitted || mode == UIMode.FULL) {
            return FormattedLayout(
                newTracked.joinToString("\n") { formatLine(it.id, it.el.rendered) }, UIMode.FULL
            )
        }

        val isSameEmittedPackage = prevEmittedPkg == null || prevEmittedPkg == packageName
        val matchCurrToEmitted = when {
            !isSameEmittedPackage -> emptyMap()
            !wasRefreshedSinceEmit -> directMatchCurrToPrev
            else -> matchTrackedAgainstEmitted(prevEmitted, newTracked)
        }
        val matchedPrevIndices = HashSet<Int>(matchCurrToEmitted.values)

        var unchangedCount = 0
        var modifiedCount = 0
        for ((currIdx, prevIdx) in matchCurrToEmitted) {
            if (newTracked[currIdx].el.rendered == prevEmitted[prevIdx].el.rendered) {
                unchangedCount++
            } else {
                modifiedCount++
            }
        }
        val matchedCount = matchCurrToEmitted.size
        val removedCount = prevEmitted.size - matchedCount
        val addedCount = newTracked.size - matchedCount

        val useFull =
            mode == UIMode.AUTO && (!isSameEmittedPackage || newTracked.isEmpty() || prevEmitted.isEmpty() || matchedCount == 0 || run {
                val changedCount = removedCount + modifiedCount + addedCount
                val totalMax = maxOf(prevEmitted.size, newTracked.size)
                changedCount >= newTracked.size * 0.7 || unchangedCount * 10 < totalMax * 3
            })

        if (useFull) {
            return FormattedLayout(
                newTracked.joinToString("\n") { formatLine(it.id, it.el.rendered) }, UIMode.FULL
            )
        }

        val lines = ArrayList<String>(removedCount + modifiedCount + addedCount)
        for (pIdx in prevEmitted.indices) {
            if (pIdx !in matchedPrevIndices) {
                val p = prevEmitted[pIdx]
                lines.add("- ${formatLine(p.id, p.el.rendered)}")
            }
        }
        for (cIdx in newTracked.indices) {
            val tracked = newTracked[cIdx]
            val prevIdx = matchCurrToEmitted[cIdx]
            if (prevIdx == null) {
                lines.add("+ ${formatLine(tracked.id, tracked.el.rendered)}")
            } else if (tracked.el.rendered != prevEmitted[prevIdx].el.rendered) {
                lines.add("~ ${formatLine(tracked.id, tracked.el.rendered)}")
            }
        }
        return FormattedLayout(
            if (lines.isNotEmpty()) lines.joinToString("\n") else "", UIMode.DIFF
        )
    }

    private fun assignTrackedElements(
        curr: List<UIElement>, packageName: String
    ): Pair<List<TrackedElement>, Map<Int, Int>> {
        if (!hasBaseline) {
            retiredByPackage.clear()
            nextId = 0
            val tracked = curr.map { el ->
                val id = if (shouldAssignId(el)) nextId++ else null
                TrackedElement(id, el)
            }
            prevElements = tracked
            prevById = tracked.mapNotNull { t -> t.id?.let { it to t } }.toMap()
            prevPackage = packageName
            hasBaseline = true
            return tracked to emptyMap()
        }

        val oldPrev = prevElements
        val oldPkg = prevPackage
        val isSamePackage = oldPkg == null || oldPkg == packageName
        if (oldPkg != null && oldPkg != packageName) {
            // 切出原应用前，把当前屏幕元素保存到原应用的历史缓存中，切回时可恢复原 ID
            val pkgRetired = retiredByPackage.getOrPut(oldPkg) { LinkedHashMap() }
            for (p in oldPrev) {
                val id = p.id ?: continue
                pkgRetired.remove(id)
                pkgRetired[id] = p.el
            }
            trimRetiredMap(pkgRetired)
        }

        val matchCurrToPrev = if (isSamePackage) matchElements(oldPrev, curr) else emptyMap()

        val usedIds = HashSet<Int>(curr.size * 2)
        for (prevIdx in matchCurrToPrev.values) {
            oldPrev[prevIdx].id?.let { usedIds.add(it) }
        }

        val pkgRetired = retiredByPackage[packageName]
        val retiredMatches = if (!pkgRetired.isNullOrEmpty()) {
            matchRetiredElements(curr, matchCurrToPrev, pkgRetired, usedIds)
        } else emptyMap()

        val resolvedIds = IntArray(curr.size) { -1 }
        val assignedMatchedIds = HashSet<Int>(curr.size * 2)
        var maxAssignedId = -1
        for (idx in curr.indices) {
            val el = curr[idx]
            if (!shouldAssignId(el)) continue
            val candidateId = matchCurrToPrev[idx]?.let { oldPrev[it].id } ?: retiredMatches[idx]
            if (candidateId != null && assignedMatchedIds.add(candidateId)) {
                resolvedIds[idx] = candidateId
                usedIds.add(candidateId)
                if (candidateId > maxAssignedId) maxAssignedId = candidateId
            }
        }
        for (idx in curr.indices) {
            val el = curr[idx]
            if (!shouldAssignId(el) || resolvedIds[idx] != -1) continue
            while (nextId in usedIds) nextId++
            val assigned = nextId++
            resolvedIds[idx] = assigned
            usedIds.add(assigned)
            if (assigned > maxAssignedId) maxAssignedId = assigned
        }
        if (maxAssignedId + 1 > nextId) {
            nextId = maxAssignedId + 1
        }
        val newTracked = curr.mapIndexed { idx, el ->
            val id = resolvedIds[idx].takeIf { it >= 0 }
            TrackedElement(id, el)
        }

        val targetRetired = retiredByPackage.getOrPut(packageName) { LinkedHashMap() }
        for (id in usedIds) targetRetired.remove(id)
        if (isSamePackage) {
            for (p in oldPrev) {
                val id = p.id ?: continue
                if (id !in usedIds) {
                    targetRetired.remove(id)
                    targetRetired[id] = p.el
                }
            }
        }
        trimRetiredMap(targetRetired)

        prevElements = newTracked
        prevById = newTracked.mapNotNull { t -> t.id?.let { it to t } }.toMap()
        prevPackage = packageName
        hasBaseline = true
        return newTracked to matchCurrToPrev
    }

    private fun matchTrackedAgainstEmitted(
        emitted: List<TrackedElement>, newTracked: List<TrackedElement>
    ): Map<Int, Int> {
        if (emitted.isEmpty() || newTracked.isEmpty()) return emptyMap()
        val emittedIdxById = HashMap<Int, Int>(emitted.size * 2)
        for (pIdx in emitted.indices) {
            emitted[pIdx].id?.let { emittedIdxById[it] = pIdx }
        }
        val result = HashMap<Int, Int>(minOf(emitted.size, newTracked.size) * 2)
        val usedPrev = BooleanArray(emitted.size)
        var hasUnmatchedNullCurr = false
        for (cIdx in newTracked.indices) {
            val id = newTracked[cIdx].id
            if (id == null) {
                hasUnmatchedNullCurr = true
                continue
            }
            val pIdx = emittedIdxById[id]
            if (pIdx != null && !usedPrev[pIdx]) {
                result[cIdx] = pIdx
                usedPrev[pIdx] = true
            }
        }
        if (hasUnmatchedNullCurr && emitted.indices.any { pIdx -> emitted[pIdx].id == null && !usedPrev[pIdx] }) {
            val currEls = newTracked.map { it.el }
            val fallbackMatches = matchElements(emitted, currEls)
            for ((cIdx, pIdx) in fallbackMatches) {
                if (cIdx !in result && !usedPrev[pIdx] && newTracked[cIdx].id == null && emitted[pIdx].id == null) {
                    result[cIdx] = pIdx
                    usedPrev[pIdx] = true
                }
            }
        }
        return result
    }

    private fun trimRetiredMap(map: LinkedHashMap<Int, UIElement>) {
        while (map.size > MAX_RETIRED_PER_PACKAGE) {
            val eldestKey = map.keys.firstOrNull() ?: break
            map.remove(eldestKey)
        }
    }

    private data class CandidateMatch(
        val prevIdx: Int, val currIdx: Int, var score: Double, val anchorEligible: Boolean = false
    )

    private fun countNonTrivialLabels(elements: List<UIElement>): Map<String, Int> {
        val counts = HashMap<String, Int>(elements.size)
        for (el in elements) {
            if (!isTrivialLabel(el.label)) {
                counts[el.label] = (counts[el.label] ?: 0) + 1
            }
        }
        return counts
    }

    private fun countResIds(elements: List<UIElement>): Map<String, Int> {
        val counts = HashMap<String, Int>(elements.size)
        for (el in elements) {
            val rid = el.effectiveResId
            if (rid.isNotEmpty()) {
                counts[rid] = (counts[rid] ?: 0) + 1
            }
        }
        return counts
    }

    private fun countRowElKeys(elements: List<UIElement>): Map<String, Int> {
        val counts = HashMap<String, Int>(elements.size)
        for (el in elements) {
            if (el.rowKey.isNotEmpty()) {
                val k = rowElementKey(el)
                counts[k] = (counts[k] ?: 0) + 1
            }
        }
        return counts
    }

    private fun rowElementKey(el: UIElement): String =
        "${el.rowKey}|${el.effectiveResId}|${el.treePath}"

    private fun uidSet(elements: List<UIElement>): Set<String> {
        val set = HashSet<String>(elements.size)
        for (el in elements) {
            if (el.uniqueId.isNotEmpty()) set.add(el.uniqueId)
        }
        return set
    }

    // uniqueId 相同的节点基本是同一节点，按索引顺序直接 1:1 配对
    private fun preMatchByUid(
        prevEls: List<UIElement>, curr: List<UIElement>
    ): Map<Int, Int> {
        val prevIdxByUid = HashMap<String, Int>(prevEls.size)
        for (pIdx in prevEls.indices) {
            val u = prevEls[pIdx].uniqueId
            if (u.isNotEmpty() && !prevIdxByUid.containsKey(u)) prevIdxByUid[u] = pIdx
        }
        val result = HashMap<Int, Int>(minOf(prevEls.size, curr.size))
        val usedPrev = BooleanArray(prevEls.size)
        for (cIdx in curr.indices) {
            val u = curr[cIdx].uniqueId
            if (u.isEmpty()) continue
            val pIdx = prevIdxByUid[u]
            if (pIdx != null && !usedPrev[pIdx]) {
                usedPrev[pIdx] = true
                result[cIdx] = pIdx
            }
        }
        return result
    }

    private fun isTrivialLabel(label: String): Boolean = label.isEmpty() || label == "?"

    private fun hasConflictingResId(p: UIElement, c: UIElement): Boolean {
        val pr = p.effectiveResId
        val cr = c.effectiveResId
        return pr.isNotEmpty() && cr.isNotEmpty() && pr != cr
    }

    private fun hasConflictingRowKey(p: UIElement, c: UIElement): Boolean {
        if (p.rowKey.isEmpty() || c.rowKey.isEmpty()) return false
        return p.rowKey != c.rowKey
    }

    private fun matchRetiredElements(
        curr: List<UIElement>,
        matchCurrToPrev: Map<Int, Int>,
        retiredMap: Map<Int, UIElement>,
        usedIds: Set<Int>
    ): Map<Int, Int> {
        val currLabelCounts = countNonTrivialLabels(curr)
        val currResIdCounts = countResIds(curr)
        val currRowElKeyCounts = countRowElKeys(curr)
        val candidates = ArrayList<CandidateMatch>()

        val retiredList = retiredMap.entries.filter { it.key !in usedIds }
        if (retiredList.isEmpty()) return emptyMap()

        // uniqueId 预匹配：滑出视口再滑回来（WebView 虚拟化列表）按 id 直接恢复
        val result = HashMap<Int, Int>()
        val usedRetired = BooleanArray(retiredList.size)
        val retiredIdxByUid = HashMap<String, Int>(retiredList.size)
        for ([rIdx, entry] in retiredList.withIndex()) {
            val u = entry.value.uniqueId
            if (u.isNotEmpty() && !retiredIdxByUid.containsKey(u)) retiredIdxByUid[u] = rIdx
        }
        val uidMatchedCurr = BooleanArray(curr.size)
        for (cIdx in curr.indices) {
            if (cIdx in matchCurrToPrev) continue
            val cEl = curr[cIdx]
            if (!shouldAssignId(cEl)) continue
            val u = cEl.uniqueId
            if (u.isEmpty()) continue
            val rIdx = retiredIdxByUid[u]
            if (rIdx != null && !usedRetired[rIdx]) {
                usedRetired[rIdx] = true
                uidMatchedCurr[cIdx] = true
                result[cIdx] = retiredList[rIdx].key
            }
        }

        for ([rIdx, entry] in retiredList.withIndex()) {
            val rEl = entry.value
            val rTrivial = isTrivialLabel(rEl.label)
            val rResId = rEl.effectiveResId
            for (cIdx in curr.indices) {
                if (cIdx in matchCurrToPrev || uidMatchedCurr[cIdx]) continue
                val cEl = curr[cIdx]
                if (!shouldAssignId(cEl)) continue
                if (rEl.inScroll != cEl.inScroll) continue
                if (rEl.inScroll && rEl.scrollContainerId.isNotEmpty() && cEl.scrollContainerId.isNotEmpty() && rEl.scrollContainerId != cEl.scrollContainerId) {
                    continue
                }
                if (hasConflictingRowKey(rEl, cEl)) continue

                val cTrivial = isTrivialLabel(cEl.label)
                val cResId = cEl.effectiveResId
                val sameResId = rResId.isNotEmpty() && rResId == cResId
                val samePath = rEl.treePath.isNotEmpty() && rEl.treePath == cEl.treePath
                val sameParentPath = rEl.parentPath.isNotEmpty() && rEl.parentPath == cEl.parentPath
                val sameRowKey = rEl.rowKey.isNotEmpty() && rEl.rowKey == cEl.rowKey
                val iou = rectIoU(rEl, cEl)
                val dx = abs(rEl.nx - cEl.nx)
                val dist = hypot(dx.toDouble(), (rEl.ny - cEl.ny).toDouble())

                val s = if (cEl.inScroll) {
                    when {
                        sameRowKey && (sameResId || samePath || (!rTrivial && !cTrivial && rEl.label == cEl.label) || (rEl.interactive && cEl.interactive && typesCompatibleForIdHint(
                            rEl.type, cEl.type
                        ))) && (currRowElKeyCounts[rowElementKey(cEl)] == 1 || iou >= 0.4) -> {
                            110.0 + iou * 10.0 - dist / 500.0
                        }

                        sameResId && typesCompatibleForIdHint(
                            rEl.type, cEl.type
                        ) && currResIdCounts[cResId] == 1 && similarSize(rEl, cEl) -> {
                            95.0 + iou * 10.0 - dist / 500.0
                        }

                        !hasConflictingResId(
                            rEl, cEl
                        ) && !rTrivial && !cTrivial && rEl.label == cEl.label && typesCompatibleForSameLabel(
                            rEl.type, cEl.type
                        ) && currLabelCounts[cEl.label] == 1 && similarSize(rEl, cEl) -> {
                            85.0 + iou * 10.0 - dist / 500.0
                        }

                        else -> -1.0
                    }
                } else {
                    when {
                        sameResId && samePath && (typesCompatibleForIdHint(
                            rEl.type, cEl.type
                        ) || rEl.interactive == cEl.interactive) -> {
                            120.0 + iou * 10.0 - dist / 500.0
                        }

                        sameResId && typesCompatibleForIdHint(
                            rEl.type, cEl.type
                        ) && (currResIdCounts[cResId] == 1 || iou >= 0.4 || dist <= 80.0) && similarSize(
                            rEl, cEl
                        ) -> {
                            96.0 + iou * 10.0 - dist / 200.0
                        }

                        rResId.isEmpty() && cResId.isEmpty() && samePath && ((!rTrivial && !cTrivial && rEl.label == cEl.label) || (rEl.interactive && cEl.interactive && typesCompatibleForIdHint(
                            rEl.type, cEl.type
                        ) && (iou >= 0.5 || (dx <= 50 && similarSize(rEl, cEl))))) -> {
                            92.0 + iou * 10.0 - dist / 400.0
                        }

                        sameParentPath && rEl.interactive && cEl.interactive && typesCompatibleForIdHint(
                            rEl.type, cEl.type
                        ) && iou >= 0.75 && dist <= 30.0 -> {
                            82.0 + iou * 10.0
                        }

                        !hasConflictingResId(
                            rEl, cEl
                        ) && !rTrivial && !cTrivial && rEl.label == cEl.label && typesCompatibleForSameLabel(
                            rEl.type, cEl.type
                        ) && (iou >= 0.4 || dist <= 80.0 || (currLabelCounts[cEl.label] == 1 && similarSize(
                            rEl, cEl
                        ))) -> {
                            80.0 + iou * 15.0 - dist / 200.0
                        }

                        else -> -1.0
                    }
                }
                if (s > 0.0) {
                    candidates.add(CandidateMatch(rIdx, cIdx, s))
                }
            }
        }
        if (candidates.isEmpty()) return result
        candidates.sortByDescending { it.score }

        val usedCurr = BooleanArray(curr.size)
        for (cIdx in result.keys) usedCurr[cIdx] = true
        for (cand in candidates) {
            if (usedRetired[cand.prevIdx] || usedCurr[cand.currIdx]) continue
            usedRetired[cand.prevIdx] = true
            usedCurr[cand.currIdx] = true
            result[cand.currIdx] = retiredList[cand.prevIdx].key
        }
        return result
    }

    private fun estimateScrollShifts(
        prevEls: List<UIElement>,
        curr: List<UIElement>,
        prevLabelCounts: Map<String, Int>,
        currLabelCounts: Map<String, Int>,
        prevResIdCounts: Map<String, Int>,
        currResIdCounts: Map<String, Int>,
        prevRowKeyCounts: Map<String, Int>,
        currRowKeyCounts: Map<String, Int>,
        uidMatches: Map<Int, Int>
    ): Map<String, Pair<Int, Int>> {
        val votesByContainer = HashMap<String, MutableList<Pair<Int, Int>>>()
        // uniqueId 相同的节点位移最可信，直接投票
        for ((cIdx, pIdx) in uidMatches) {
            val p = prevEls[pIdx]
            val c = curr[cIdx]
            if (!p.inScroll || !c.inScroll || p.isOut || c.isOut) continue
            if (p.scrollContainerId != c.scrollContainerId) continue
            val key = p.scrollContainerId.ifEmpty { DEFAULT_SCROLL_KEY }
            votesByContainer.getOrPut(key) { ArrayList() }.add((c.nx - p.nx) to (c.ny - p.ny))
        }
        for (p in prevEls) {
            if (!p.inScroll || p.isOut) continue
            val pTrivial = isTrivialLabel(p.label)
            val pResId = p.effectiveResId
            for (c in curr) {
                if (!c.inScroll || c.isOut || p.scrollContainerId != c.scrollContainerId) continue
                if (hasConflictingRowKey(p, c) || hasConflictingResId(p, c)) continue
                val cTrivial = isTrivialLabel(c.label)
                val isUniqueRow =
                    p.rowKey.isNotEmpty() && p.rowKey == c.rowKey && prevRowKeyCounts[rowElementKey(
                        p
                    )] == 1 && currRowKeyCounts[rowElementKey(c)] == 1 && (p.effectiveResId == c.effectiveResId || p.label == c.label || (p.treePath.isNotEmpty() && p.treePath == c.treePath))
                val isUniqueLabel =
                    !pTrivial && !cTrivial && p.label == c.label && prevLabelCounts[p.label] == 1 && currLabelCounts[c.label] == 1 && typesCompatibleForSameLabel(
                        p.type, c.type
                    ) && similarSize(p, c)
                val isUniqueRes =
                    pResId.isNotEmpty() && pResId == c.effectiveResId && prevResIdCounts[pResId] == 1 && currResIdCounts[pResId] == 1 && typesCompatibleForIdHint(
                        p.type, c.type
                    ) && similarSize(p, c)
                if (isUniqueRow || isUniqueLabel || isUniqueRes) {
                    val key = p.scrollContainerId.ifEmpty { DEFAULT_SCROLL_KEY }
                    votesByContainer.getOrPut(key) { ArrayList() }
                        .add((c.nx - p.nx) to (c.ny - p.ny))
                }
            }
        }
        val result = HashMap<String, Pair<Int, Int>>()
        for ((key, votes) in votesByContainer) {
            if (votes.isEmpty()) continue
            var bestCluster: List<Pair<Int, Int>> = emptyList()
            for (v in votes) {
                val cluster =
                    votes.filter { abs(it.first - v.first) <= 35 && abs(it.second - v.second) <= 35 }
                if (cluster.size > bestCluster.size) bestCluster = cluster
            }
            if (bestCluster.isNotEmpty()) {
                val avgDx = bestCluster.sumOf { it.first } / bestCluster.size
                val avgDy = bestCluster.sumOf { it.second } / bestCluster.size
                result[key] = avgDx to avgDy
            }
        }
        return result
    }

    private fun matchElements(
        prev: List<TrackedElement>, curr: List<UIElement>
    ): Map<Int, Int> {
        if (prev.isEmpty() || curr.isEmpty()) return emptyMap()

        val prevEls = prev.map { it.el }
        val prevLabelCounts = countNonTrivialLabels(prevEls)
        val currLabelCounts = countNonTrivialLabels(curr)
        val prevResIdCounts = countResIds(prevEls)
        val currResIdCounts = countResIds(curr)
        val prevRowKeyCounts = countRowElKeys(prevEls)
        val currRowKeyCounts = countRowElKeys(curr)
        val prevUids = uidSet(prevEls)
        val currUids = uidSet(curr)

        // uniqueId 预匹配：同 id 直接固定，并作为最可靠的锚点（供 contextBonus 与位移估计使用）
        val uidMatches = preMatchByUid(prevEls, curr)
        val uidMatchedPrev = BooleanArray(prev.size)
        val uidMatchedCurr = BooleanArray(curr.size)
        for ((cIdx, pIdx) in uidMatches) {
            uidMatchedPrev[pIdx] = true
            uidMatchedCurr[cIdx] = true
        }

        val scrollShifts = estimateScrollShifts(
            prevEls,
            curr,
            prevLabelCounts,
            currLabelCounts,
            prevResIdCounts,
            currResIdCounts,
            prevRowKeyCounts,
            currRowKeyCounts,
            uidMatches
        )

        val candidates = ArrayList<CandidateMatch>()
        val existingPairKeys = HashSet<Long>()
        for (pIdx in prev.indices) {
            if (uidMatchedPrev[pIdx]) continue
            val pEl = prev[pIdx].el
            for (cIdx in curr.indices) {
                if (uidMatchedCurr[cIdx]) continue
                val cEl = curr[cIdx]
                val s = scoreMatch(
                    pEl,
                    cEl,
                    prevLabelCounts,
                    currLabelCounts,
                    prevResIdCounts,
                    currResIdCounts,
                    prevRowKeyCounts,
                    currRowKeyCounts,
                    scrollShifts,
                    prevUids,
                    currUids
                )
                if (s > 0.0) {
                    val pRes = pEl.effectiveResId
                    val cRes = cEl.effectiveResId
                    val isUniqueAnchor =
                        s >= 72.0 && ((!isTrivialLabel(pEl.label) && pEl.label == cEl.label && prevLabelCounts[pEl.label] == 1 && currLabelCounts[cEl.label] == 1) || (pRes.isNotEmpty() && pRes == cRes && prevResIdCounts[pRes] == 1 && currResIdCounts[cRes] == 1) || (pEl.rowKey.isNotEmpty() && pEl.rowKey == cEl.rowKey && prevRowKeyCounts[rowElementKey(
                            pEl
                        )] == 1 && currRowKeyCounts[rowElementKey(cEl)] == 1))
                    candidates.add(CandidateMatch(pIdx, cIdx, s, anchorEligible = isUniqueAnchor))
                    existingPairKeys.add((pIdx.toLong() shl 32) or (cIdx.toLong() and 0xffffffffL))
                }
            }
        }

        // 选择高置信度唯一锚点，辅助列表中相同文字（如多个"查看"）及位移后的无文字图标对齐
        val anchorCandidates =
            candidates.filter { it.anchorEligible }.sortedByDescending { it.score }
        val anchorUsedPrev = BooleanArray(prev.size)
        val anchorUsedCurr = BooleanArray(curr.size)
        val anchors = ArrayList<Pair<Int, Int>>()
        // uniqueId 相同的配对是最可靠的锚点，先行加入
        for ((cIdx, pIdx) in uidMatches) anchors.add(pIdx to cIdx)
        for (cand in anchorCandidates) {
            if (anchorUsedPrev[cand.prevIdx] || anchorUsedCurr[cand.currIdx]) continue
            anchorUsedPrev[cand.prevIdx] = true
            anchorUsedCurr[cand.currIdx] = true
            anchors.add(cand.prevIdx to cand.currIdx)
        }

        if (anchors.isNotEmpty()) {
            fun contextBonus(pIdx: Int, cIdx: Int): Double {
                val p = prevEls[pIdx]
                val c = curr[cIdx]
                if (p.inScroll != c.inScroll) return 0.0
                if (hasConflictingRowKey(p, c) || hasConflictingResId(p, c)) return 0.0
                val eligibleForContext =
                    (!isTrivialLabel(p.label) && !isTrivialLabel(c.label) && p.label == c.label) || (p.effectiveResId.isNotEmpty() && p.effectiveResId == c.effectiveResId) || (isTrivialLabel(
                        p.label
                    ) && isTrivialLabel(c.label))
                if (!eligibleForContext) return 0.0
                val dx = c.nx - p.nx
                val dy = c.ny - p.ny
                var best = 0.0
                for ([pA, cA] in anchors) {
                    if (pA == pIdx && cA == cIdx) continue
                    val pAnchor = prevEls[pA]
                    val cAnchor = curr[cA]
                    if (pAnchor.inScroll != p.inScroll || cAnchor.inScroll != c.inScroll) continue
                    val closeInOrder = abs(pIdx - pA) <= 4 && abs(cIdx - cA) <= 4
                    val closeInSpace = hypot(
                        (p.nx - pAnchor.nx).toDouble(), (p.ny - pAnchor.ny).toDouble()
                    ) <= 250.0 && hypot(
                        (c.nx - cAnchor.nx).toDouble(), (c.ny - cAnchor.ny).toDouble()
                    ) <= 250.0
                    if (!closeInOrder && !closeInSpace) continue
                    val dxA = cAnchor.nx - pAnchor.nx
                    val dyA = cAnchor.ny - pAnchor.ny
                    if (abs(dx - dxA) <= 25 && abs(dy - dyA) <= 25) {
                        val b = 45.0 + if (pIdx - pA == cIdx - cA) 25.0 else 0.0
                        if (b > best) best = b
                    }
                }
                return best
            }

            for (cand in candidates) {
                if (!cand.anchorEligible) {
                    cand.score += contextBonus(cand.prevIdx, cand.currIdx)
                }
            }

            // 位移较大的同类型无文字图标（如横幅/键盘弹出或列表滑动），依附近锚点一致位移补全匹配
            for (pIdx in prevEls.indices) {
                if (uidMatchedPrev[pIdx]) continue
                val p = prevEls[pIdx]
                if (!isTrivialLabel(p.label)) continue
                for (cIdx in curr.indices) {
                    if (uidMatchedCurr[cIdx]) continue
                    val key = (pIdx.toLong() shl 32) or (cIdx.toLong() and 0xffffffffL)
                    if (key in existingPairKeys) continue
                    val c = curr[cIdx]
                    if (!isTrivialLabel(c.label) || p.type != c.type || p.isOut != c.isOut || p.inScroll != c.inScroll) continue
                    if (p.scrollContainerId != c.scrollContainerId && p.scrollContainerId.isNotEmpty() && c.scrollContainerId.isNotEmpty()) continue
                    if (hasConflictingResId(p, c) || hasConflictingRowKey(p, c) || !similarSize(
                            p, c
                        )
                    ) continue
                    val dx = c.nx - p.nx
                    val dy = c.ny - p.ny
                    var bestBonus = 0.0
                    for ([pA, cA] in anchors) {
                        if (abs(pIdx - pA) > 5 || abs(cIdx - cA) > 5) continue
                        val dxA = curr[cA].nx - prevEls[pA].nx
                        val dyA = curr[cA].ny - prevEls[pA].ny
                        if (abs(dx - dxA) <= 25 && abs(dy - dyA) <= 25) {
                            val b = 58.0 + if (pIdx - pA == cIdx - cA) 10.0 else 0.0
                            if (b > bestBonus) bestBonus = b
                        }
                    }
                    if (bestBonus > 0.0) {
                        candidates.add(CandidateMatch(pIdx, cIdx, bestBonus))
                    }
                }
            }
        }

        val ungroupedAnchorShift = if (scrollShifts.isEmpty() && anchors.isNotEmpty()) {
            val shifts = anchors.map { [pA, cA] ->
                (curr[cA].nx - prevEls[pA].nx) to (curr[cA].ny - prevEls[pA].ny)
            }.filter { abs(it.first) >= 80 || abs(it.second) >= 80 }
            shifts.groupingBy { [dx, dy] -> (dx / 40) to (dy / 40) }.eachCount()
                .maxByOrNull { it.value }?.let { entry ->
                    shifts.first { [dx, dy] -> (dx / 40 to dy / 40) == entry.key }
                }
        } else null

        if (ungroupedAnchorShift != null) {
            val [sdx, sdy] = ungroupedAnchorShift
            candidates.removeAll { cand ->
                val p = prevEls[cand.prevIdx]
                val c = curr[cand.currIdx]
                val isDuplicateOrTrivial = isTrivialLabel(p.label) || (prevLabelCounts[p.label]
                    ?: 0) > 1 || (currLabelCounts[c.label] ?: 0) > 1
                if (!isDuplicateOrTrivial) return@removeAll false
                val dx = c.nx - p.nx
                val dy = c.ny - p.ny
                val stationary = abs(dx) <= 40 && abs(dy) <= 40 && rectIoU(p, c) >= 0.3
                val agreesWithShift = abs(dx - sdx) <= 60 && abs(dy - sdy) <= 60
                !stationary && !agreesWithShift
            }
        }

        candidates.sortByDescending { it.score }

        val usedPrev = BooleanArray(prev.size)
        val usedCurr = BooleanArray(curr.size)
        val currToPrev = HashMap<Int, Int>(minOf(prev.size, curr.size) * 2)

        // uniqueId 预匹配先固定，不参与后续竞争
        for ((cIdx, pIdx) in uidMatches) {
            currToPrev[cIdx] = pIdx
            usedPrev[pIdx] = true
            usedCurr[cIdx] = true
        }
        for (cand in candidates) {
            if (usedPrev[cand.prevIdx] || usedCurr[cand.currIdx]) continue
            usedPrev[cand.prevIdx] = true
            usedCurr[cand.currIdx] = true
            currToPrev[cand.currIdx] = cand.prevIdx
        }
        return currToPrev
    }

    private fun scoreMatch(
        p: UIElement,
        c: UIElement,
        prevLabelCounts: Map<String, Int>,
        currLabelCounts: Map<String, Int>,
        prevResIdCounts: Map<String, Int>,
        currResIdCounts: Map<String, Int>,
        prevRowKeyCounts: Map<String, Int>,
        currRowKeyCounts: Map<String, Int>,
        scrollShifts: Map<String, Pair<Int, Int>>,
        prevUids: Set<String>,
        currUids: Set<String>
    ): Double {
        // uniqueId 强匹配（API 33+，WebView/Chromium 140+ 为 DOM 节点设置稳定 id）：
        // 同 id 基本可断定同一节点，不被 isOut/inScroll 等规则否决；
        // id 不同不否决（节点重建后 id 会变，仍需后续特征匹配），
        // 仅当双方 id 都非空且各自在对方帧中都能找到同 id 节点时否决，防同 label 重复项互换
        val pu = p.uniqueId
        val cu = c.uniqueId
        if (pu.isNotEmpty() && cu.isNotEmpty()) {
            if (pu == cu) return 200.0 + rectIoU(p, c)
            if (pu in currUids || cu in prevUids) return -1.0
        }

        if (p.isOut != c.isOut) return -1.0
        if (p.inScroll != c.inScroll) return -1.0
        if (p.inScroll && p.scrollContainerId.isNotEmpty() && c.scrollContainerId.isNotEmpty() && p.scrollContainerId != c.scrollContainerId) {
            return -1.0
        }
        if (hasConflictingRowKey(p, c)) return -1.0

        val iou = rectIoU(p, c)
        val dx = abs(p.nx - c.nx)
        val dy = abs(p.ny - c.ny)
        val dist = hypot(dx.toDouble(), dy.toDouble())
        val pRes = p.effectiveResId
        val cRes = c.effectiveResId
        val sameResId = pRes.isNotEmpty() && pRes == cRes
        val samePath = p.treePath.isNotEmpty() && p.treePath == c.treePath
        val sameParentPath = p.parentPath.isNotEmpty() && p.parentPath == c.parentPath
        val sameRowKey = p.rowKey.isNotEmpty() && p.rowKey == c.rowKey
        val sameType = p.type == c.type

        val pTrivial = isTrivialLabel(p.label)
        val cTrivial = isTrivialLabel(c.label)

        // 滚动容器内的预测位移
        val containerShift = if (p.inScroll) {
            scrollShifts[p.scrollContainerId.ifEmpty { DEFAULT_SCROLL_KEY }]
        } else null
        val predDx = if (containerShift != null) abs((p.nx + containerShift.first) - c.nx) else dx
        val predDy = if (containerShift != null) abs((p.ny + containerShift.second) - c.ny) else dy
        val predDist = hypot(predDx.toDouble(), predDy.toDouble())
        val hasLargeScroll =
            containerShift != null && (abs(containerShift.first) > 40 || abs(containerShift.second) > 40)

        // 同行容器唯一指纹匹配
        if (p.inScroll && sameRowKey && (sameResId || samePath || (!pTrivial && !cTrivial && p.label == c.label) || (p.interactive && c.interactive && typesCompatibleForIdHint(
                p.type, c.type
            )))
        ) {
            if (!hasConflictingResId(p, c)) {
                val isUniqueRow =
                    prevRowKeyCounts[rowElementKey(p)] == 1 && currRowKeyCounts[rowElementKey(c)] == 1
                if (isUniqueRow || predDist <= 80.0 || iou >= 0.35) {
                    val bonus =
                        (if (sameResId) 10.0 else 0.0) + (if (samePath) 8.0 else 0.0) + (if (p.label == c.label) 6.0 else 0.0)
                    return 108.0 + bonus - predDist / 400.0
                }
            }
        }

        // 固定元素的强指纹匹配
        if (!p.inScroll && sameResId) {
            val compat =
                typesCompatibleForIdHint(p.type, c.type) || (p.interactive && c.interactive)
            if (compat && samePath) {
                val labelBonus = if (!pTrivial && p.label == c.label) 12.0 else 0.0
                return 128.0 + labelBonus + iou * 10.0 - dist / 2000.0
            }
            val isUniqueRes = prevResIdCounts[pRes] == 1 && currResIdCounts[cRes] == 1
            if (compat && isUniqueRes) {
                val sim = if (!pTrivial && !cTrivial) labelSimilarity(p.label, c.label) else 0.0
                val sameLabel = !pTrivial && p.label == c.label
                if (sameLabel || p.interactive || c.interactive || p.type == "Edit" || c.type == "Edit" || sim >= 0.35 || iou >= 0.65) {
                    val labelBonus = if (sameLabel) 10.0 else sim * 8.0
                    return 112.0 + labelBonus + iou * 10.0 - dist / 1500.0
                }
            }
        }

        // 无 resourceId 时的固定层级路径匹配
        if (!p.inScroll && pRes.isEmpty() && cRes.isEmpty() && samePath) {
            if (!pTrivial && !cTrivial && p.label == c.label && typesCompatibleForSameLabel(
                    p.type, c.type
                )
            ) {
                return 122.0 + iou * 10.0 - dist / 2000.0
            }
            if (p.interactive && c.interactive && typesCompatibleForIdHint(
                    p.type, c.type
                ) && (iou >= 0.45 || (similarSize(p, c) && dx <= 60))
            ) {
                return 94.0 + iou * 10.0 - dist / 1500.0
            }
        }

        // 3. 同一父节点同槽位切换的双子视图（如 FrameLayout 下 btn_send 与 btn_stop 交替显示）
        if (hasConflictingResId(p, c)) {
            if (!pTrivial && !cTrivial && p.label == c.label && iou >= 0.85) {
                // 允许合并节点等情况下的极高重合度同文案匹配
            } else if (!p.inScroll && sameParentPath && p.interactive && c.interactive && typesCompatibleForIdHint(
                    p.type, c.type
                ) && iou >= 0.7 && dist <= 35.0 && (currResIdCounts[pRes]
                    ?: 0) == 0 && (prevResIdCounts[cRes] ?: 0) == 0
            ) {
                return 78.0 + iou * 10.0
            } else {
                return -1.0
            }
        }

        // 相同非空且非 "?" 的文字
        if (!pTrivial && !cTrivial && p.label == c.label) {
            if (!typesCompatibleForSameLabel(p.type, c.type)) return -1.0
            val typeBonus = when {
                sameType -> 10.0
                p.type in TEXT_BTN_EDIT_GROUP && c.type in TEXT_BTN_EDIT_GROUP -> 5.0
                else -> 2.0
            }
            if (hasLargeScroll) {
                val isUniqueLabel = prevLabelCounts[p.label] == 1 && currLabelCounts[c.label] == 1
                if (predDist <= 65.0 && similarSize(p, c)) {
                    return 92.0 + typeBonus + (if (sameResId) 12.0 else 0.0) - predDist / 100.0
                }
                if (isUniqueLabel && similarSize(p, c)) {
                    return 75.0 + typeBonus - predDist / 200.0
                }
                return -1.0
            }
            if (sameResId) {
                return 100.0 + typeBonus + iou * 20.0 + (1.0 - dist / 1500.0) * 10.0
            }
            if (iou >= 0.3 || dist <= 80.0) {
                return 90.0 + typeBonus + iou * 20.0 + (1.0 - dist / 100.0) * 10.0
            }
            val isUniqueLabel = prevLabelCounts[p.label] == 1 && currLabelCounts[c.label] == 1
            if (isUniqueLabel) {
                val sizeBonus = if (similarSize(p, c)) 5.0 else 0.0
                return 72.0 + typeBonus + sizeBonus - dist / 100.0
            }
            if (similarSize(p, c) && ((dx <= 80 && dy <= 550) || (dy <= 80 && dx <= 550))) {
                return 68.0 + typeBonus - dist / 30.0
            }
            if (similarSize(p, c) && dist <= 350.0) {
                return 55.0 + typeBonus - dist / 20.0
            }
            return -1.0
        }

        if (!sameResId && p.interactive != c.interactive && iou < 0.7) return -1.0

        // 相同非空 resourceId（滚动列表内或未覆盖到的情况）
        if (sameResId && typesCompatibleForIdHint(p.type, c.type)) {
            if (p.inScroll && !p.interactive && p.type != "Edit" && !pTrivial && !cTrivial) {
                if (DIGIT_RUN.replace(p.label, "#") != DIGIT_RUN.replace(c.label, "#")) {
                    return -1.0
                }
            }
            val typeBonus = if (sameType) 6.0 else 0.0
            val sim = if (!pTrivial && !cTrivial) labelSimilarity(p.label, c.label) else 0.0
            if (hasLargeScroll) {
                if (predDist <= 65.0 && similarSize(
                        p, c
                    ) && (sim >= 0.35 || p.interactive || p.type == "Edit")
                ) {
                    return 86.0 + typeBonus + sim * 15.0 - predDist / 100.0
                }
                val isUniqueRes = prevResIdCounts[pRes] == 1 && currResIdCounts[cRes] == 1
                if (isUniqueRes && similarSize(p, c)) {
                    return 76.0 + typeBonus + sim * 15.0 - predDist / 150.0
                }
                return -1.0
            }
            if (p.type == "Edit" || c.type == "Edit" || p.type == "Scroll") {
                return 82.0 + typeBonus + iou * 15.0 + sim * 10.0 - dist / 100.0
            }
            if (iou >= 0.65 && dist <= 60.0) {
                return 80.0 + typeBonus + iou * 15.0 + sim * 15.0
            }
            val isUniqueRes = prevResIdCounts[pRes] == 1 && currResIdCounts[cRes] == 1
            if (isUniqueRes && similarSize(
                    p, c
                ) && ((dx <= 80 && dy <= 550) || (dy <= 80 && dx <= 550))
            ) {
                return 76.0 + typeBonus + sim * 15.0 + iou * 10.0 - dist / 80.0
            }
            if (sim >= 0.35 && (iou >= 0.25 || dist <= 140.0 || (dx <= 60 && dy <= 400))) {
                return 72.0 + typeBonus + sim * 20.0 + iou * 10.0 - dist / 60.0
            }
            return -1.0
        }

        // 无 resourceId 的 Edit 输入框
        if (p.type == "Edit" && c.type == "Edit") {
            val sim = if (!pTrivial && !cTrivial) labelSimilarity(p.label, c.label) else 0.0
            if (iou >= 0.45 || dist <= 60.0) {
                return 75.0 + iou * 20.0 + sim * 10.0 - dist / 50.0
            }
            if (similarSize(p, c) && dx <= 40 && dy <= 500) {
                return 64.0 + sim * 10.0 - dist / 100.0
            }
        }
        if ((p.type == "Edit" || c.type == "Edit") && p.type in EDIT_LIKE && c.type in EDIT_LIKE && iou >= 0.65 && dist <= 40.0) {
            val sim = if (!pTrivial && !cTrivial) labelSimilarity(p.label, c.label) else 0.0
            return 68.0 + iou * 15.0 + sim * 10.0
        }

        // 同类型（或文本/按钮互转且重合）无文字 / "?" 图标或滚动容器
        if (pTrivial && cTrivial && (sameType || (iou >= 0.8 && p.type in TEXT_BTN_GROUP && c.type in TEXT_BTN_GROUP))) {
            if (hasLargeScroll) {
                if (predDist <= 45.0 && similarSize(p, c)) {
                    return 68.0 - predDist / 10.0 + (if (sameType) 4.0 else 0.0)
                }
                return -1.0
            }
            if (iou >= 0.55 || (dist <= 35.0 && similarSize(p, c))) {
                return 65.0 + iou * 20.0 - dist / 10.0 + (if (sameType) 4.0 else 0.0)
            }
            return -1.0
        }

        // 同位置、兼容类型、文字高度相似（例如数字变化："消息(1)" -> "消息(2)"、"关注" -> "已关注"）
        val compatForText = typesCompatible(
            p.type, c.type
        ) || (iou >= 0.7 && p.type in TEXT_BTN_GROUP && c.type in TEXT_BTN_GROUP)
        if (compatForText && !pTrivial && !cTrivial) {
            val sim = labelSimilarity(p.label, c.label)
            if (sim >= 0.4) {
                if (hasLargeScroll) {
                    if (predDist <= 50.0 && similarSize(p, c)) {
                        return 62.0 + sim * 20.0 + (if (sameType) 4.0 else 0.0) - predDist / 25.0
                    }
                    return -1.0
                }
                if (iou >= 0.5 || (dist <= 50.0 && similarSize(p, c))) {
                    return 60.0 + sim * 20.0 + iou * 10.0 + (if (sameType) 4.0 else 0.0) - dist / 25.0
                }
            }
        }

        // 相同框位
        if (!hasLargeScroll && (sameType || (p.type in TEXT_BTN_GROUP && c.type in TEXT_BTN_GROUP)) && p.interactive == c.interactive && ((iou >= 0.82 && dist <= 18.0) || (!p.inScroll && p.interactive && sameParentPath && iou >= 0.6 && dist <= 40.0))) {
            return 50.0 + iou * 10.0 + (if (sameType) 3.0 else 0.0)
        }

        return -1.0
    }

    private fun typesCompatible(a: String, b: String): Boolean {
        if (a == b) return true
        return (a == "View" || a == "Text") && (b == "View" || b == "Text")
    }

    private fun typesCompatibleForSameLabel(a: String, b: String): Boolean {
        if (a == b) return true
        return a != "Scroll" && b != "Scroll"
    }

    private fun typesCompatibleForIdHint(a: String, b: String): Boolean {
        if (a == b) return true
        if (a in TEXT_BTN_EDIT_GROUP && b in TEXT_BTN_EDIT_GROUP) return true
        return a in CHECK_SWITCH_BTN_GROUP && b in CHECK_SWITCH_BTN_GROUP
    }

    private fun rectIoU(a: UIElement, b: UIElement): Double {
        val iw = minOf(a.nRight, b.nRight) - maxOf(a.nLeft, b.nLeft)
        val ih = minOf(a.nBottom, b.nBottom) - maxOf(a.nTop, b.nTop)
        if (iw <= 0 || ih <= 0) return 0.0
        val inter = iw.toLong() * ih
        val union = a.nArea + b.nArea - inter
        return if (union <= 0L) 0.0 else inter.toDouble() / union
    }

    private fun similarSize(a: UIElement, b: UIElement): Boolean {
        val wMax = maxOf(a.nWidth, b.nWidth).coerceAtLeast(1)
        val wMin = minOf(a.nWidth, b.nWidth)
        val hMax = maxOf(a.nHeight, b.nHeight).coerceAtLeast(1)
        val hMin = minOf(a.nHeight, b.nHeight)
        return wMin.toDouble() / wMax >= 0.5 && hMin.toDouble() / hMax >= 0.5
    }

    private fun labelSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val la = a.lowercase()
        val lb = b.lowercase()
        if (la == lb) return 0.95
        val sa = DIGIT_RUN.replace(la, "#")
        val sb = DIGIT_RUN.replace(lb, "#")
        if (sa == sb) return 0.85

        if (la.length < 2 || lb.length < 2) {
            val aChars = la.toSet()
            val bChars = lb.toSet()
            val inter = aChars.count { it in bChars }
            return (2.0 * inter) / (aChars.size + bChars.size)
        }

        val bigramsA = HashMap<String, Int>(la.length)
        for (i in 0 until la.length - 1) {
            val bg = la.substring(i, i + 2)
            bigramsA[bg] = (bigramsA[bg] ?: 0) + 1
        }
        var overlap = 0
        for (i in 0 until lb.length - 1) {
            val bg = lb.substring(i, i + 2)
            val cnt = bigramsA[bg] ?: 0
            if (cnt > 0) {
                overlap++
                bigramsA[bg] = cnt - 1
            }
        }
        val total = (la.length - 1) + (lb.length - 1)
        return if (total <= 0) 0.0 else (2.0 * overlap) / total
    }

    companion object {
        private const val MAX_RETIRED_PER_PACKAGE = 300
        private const val DEFAULT_SCROLL_KEY = "__default_scroll__"
        private val DIGIT_RUN = Regex("\\d+")
        private val EXACT_SEGMENT_OUTER_SPLIT = Regex("[/|·，、；：]+")
        private val EXACT_WHITESPACE_SPLIT = Regex("\\s+")
        private val EDIT_LIKE = setOf("Edit", "Btn", "View", "Text")
        private val TEXT_BTN_GROUP = setOf("View", "Text", "Btn", "Img")
        private val TEXT_BTN_EDIT_GROUP = setOf("View", "Text", "Btn", "Img", "Edit")
        private val CHECK_SWITCH_BTN_GROUP = setOf("Check", "Switch", "Btn")
    }
}
