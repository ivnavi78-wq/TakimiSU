package tachiyomi.domain.chapter.interactor

import tachiyomi.domain.chapter.model.Chapter

class ShouldUpdateDbChapter {

    fun await(dbChapter: Chapter, sourceChapter: Chapter): Boolean {
        return dbChapter.scanlator != sourceChapter.scanlator ||
            dbChapter.name != sourceChapter.name ||
            // An unknown remote date is not a change; refresh keeps the existing date.
            (sourceChapter.dateUpload != 0L && dbChapter.dateUpload != sourceChapter.dateUpload) ||
            dbChapter.chapterNumber != sourceChapter.chapterNumber ||
            dbChapter.sourceOrder != sourceChapter.sourceOrder ||
            dbChapter.memo != sourceChapter.memo
    }
}
