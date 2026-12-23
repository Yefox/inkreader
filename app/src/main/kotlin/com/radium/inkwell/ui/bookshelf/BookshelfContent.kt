package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups

/** 书架顶栏的来源筛选：网络小说（书源在线书）与本地资源（导入的 txt / EPUB / MOBI / 合订本）。 */
enum class ShelfSource {
    ALL, NET, LOCAL;

    fun matches(book: BookEntity): Boolean = when (this) {
        ALL -> true
        NET -> book.type == BookType.NET
        LOCAL -> book.type != BookType.NET
    }
}

/** 首屏用同一份书架数据决定筛选栏、书籍位置和继续阅读卡。 */
internal data class BookshelfContent(
    val allBooks: List<BookEntity>,
    val books: List<BookEntity>,
    val groups: List<String>,
    val group: String?,
    val source: ShelfSource,
    val allHidden: Boolean,
    val continuingBook: BookEntity?,
) {
    val booksBelowContinueCard = if (continuingBook == null) books else books.filter { it.id != continuingBook.id }

    /** 收起隐藏区时，后台筛选的新快照和收窄的选中集合都可能还没到。 */
    fun selectedBooks(selected: Set<String>, showHidden: Boolean): List<BookEntity> =
        if (selected.isEmpty()) emptyList() else books.filter { it.id in selected && (showHidden || !it.hidden) }
}

internal fun bookshelfContent(
    allBooks: List<BookEntity>,
    group: String?,
    showHidden: Boolean,
    frozenOrder: List<String>?,
    source: ShelfSource = ShelfSource.ALL,
): BookshelfContent {
    val accessible = if (showHidden) allBooks else allBooks.filterNot { it.hidden }
    // 来源筛选与分组串联：先按来源收窄，分组条也只列当前来源下真实存在的分组。
    val bySource = if (source == ShelfSource.ALL) accessible else accessible.filter { source.matches(it) }
    val groups = bySource.asSequence()
        .flatMap { ShelfGroups.names(it.groupName) }
        .distinct()
        .sorted()
        .toList()
    // 分组删除、切来源或收起隐藏区后也在同一帧回到「全部」，避免中间露出一个空分组。
    val activeGroup = group?.takeIf { it == BookshelfViewModel.UNGROUPED || it in groups }
    val visible = if (activeGroup == null) bySource else bySource.filter { it.inBookshelfGroup(activeGroup) }
    val ordered = when {
        frozenOrder == null -> visible
        visible.size == frozenOrder.size && visible.indices.all { visible[it].id == frozenOrder[it] } -> visible
        else -> {
            // 只从当前可见书里取最新实体。按旧顺序取走后，新增书保持当前的相对顺序。
            val remaining = visible.associateByTo(LinkedHashMap<String, BookEntity>(visible.size * 2)) { it.id }
            buildList(visible.size) {
                for (id in frozenOrder) remaining.remove(id)?.let { add(it) }
                addAll(remaining.values)
            }
        }
    }
    return BookshelfContent(
        allBooks = allBooks,
        books = ordered,
        groups = groups,
        group = activeGroup,
        source = source,
        allHidden = allBooks.isNotEmpty() && accessible.isEmpty(),
        // 用冻结后的顺序决定卡片，关书动画仍能缩回原来点开的书位。
        // 筛选来源或分组时不顶「继续阅读」卡，免得它混在筛选结果里。
        continuingBook = if (activeGroup == null && source == ShelfSource.ALL) {
            ordered.firstOrNull { it.lastActiveAt() > 0L }
        } else null,
    )
}

internal fun BookEntity.inBookshelfGroup(group: String?): Boolean = when (group) {
    null -> true
    BookshelfViewModel.UNGROUPED -> groupName.isBlank()
    else -> group in ShelfGroups.names(groupName)
}
