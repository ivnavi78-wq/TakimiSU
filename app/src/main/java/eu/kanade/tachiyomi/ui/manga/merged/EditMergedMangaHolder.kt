package eu.kanade.tachiyomi.ui.manga.merged

import android.view.View
import androidx.core.view.ViewCompat
import coil3.dispose
import coil3.load
import coil3.request.transformations
import coil3.transform.RoundedCornersTransformation
import eu.davidea.viewholders.FlexibleViewHolder
import eu.kanade.tachiyomi.databinding.EditMergedSettingsItemBinding
import eu.kanade.tachiyomi.util.system.dpToPx
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class EditMergedMangaHolder(view: View, val adapter: EditMergedMangaAdapter) : FlexibleViewHolder(view, adapter) {

    lateinit var reference: MergedMangaReference
    var binding = EditMergedSettingsItemBinding.bind(view)

    init {
        setDragHandleView(binding.reorder)
        // KMK -->
        // Use the bound identity. Positions can change when another entry is moved.
        for ((label, offset) in listOf(KMR.strings.action_move_up to -1, KMR.strings.action_move_down to 1)) {
            ViewCompat.addAccessibilityAction(binding.reorder, view.context.stringResource(label)) { _, _ ->
                adapter.isPriorityOrder && ::reference.isInitialized &&
                    adapter.editMergedMangaItemListener.moveByPriority(reference.id, offset)
            }
        }
        binding.cover.setOnClickListener {
            adapter.editMergedMangaItemListener.onOpenEntryClick(bindingAdapterPosition)
        }
        // KMK <--
        binding.remove.setOnClickListener {
            adapter.editMergedMangaItemListener.onDeleteClick(bindingAdapterPosition)
        }
        binding.getChapterUpdates.setOnClickListener {
            adapter.editMergedMangaItemListener.onToggleChapterUpdatesClicked(bindingAdapterPosition)
        }
        binding.download.setOnClickListener {
            adapter.editMergedMangaItemListener.onToggleChapterDownloadsClicked(bindingAdapterPosition)
        }
        setHandelAlpha(adapter.isPriorityOrder)
    }

    override fun onItemReleased(position: Int) {
        super.onItemReleased(position)
        adapter.editMergedMangaItemListener.onItemReleased(position)
    }

    fun bind(item: EditMergedMangaItem) {
        // KMK -->
        reference = adapter.pendingReference(item)
        setHandelAlpha(adapter.isPriorityOrder)
        if (item.mergedManga == null) {
            binding.cover.dispose()
            binding.cover.setImageDrawable(null)
        }
        // KMK <--
        item.mergedManga?.let {
            binding.cover.load(it) {
                transformations(RoundedCornersTransformation(4.dpToPx.toFloat()))
            }
        }

        binding.title.text = Injekt.get<SourceManager>().getOrStub(item.mergedMangaReference.mangaSourceId).toString()
        binding.subtitle.text = item.mergedManga?.title
        updateDownloadChaptersIcon(reference.downloadChapters)
        updateChapterUpdatesIcon(reference.getChapterUpdates)

        // KMK -->
        binding.cover.contentDescription = listOfNotNull(binding.subtitle.text, binding.title.text)
            .filter { it.isNotBlank() }.joinToString(", ")
        binding.holder.setCardBackgroundColor(adapter.colorScheme.surfaceElevation)
        binding.remove.imageTintList = adapter.colorScheme.imageButtonTintList
        // KMK <--
    }

    fun setHandelAlpha(isPriorityOrder: Boolean) {
        // KMK -->
        binding.reorder.importantForAccessibility = if (isPriorityOrder) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // KMK <--
        binding.reorder.alpha = when (isPriorityOrder) {
            true -> 1F
            false -> 0.5F
        }
    }

    fun updateDownloadChaptersIcon(setTint: Boolean) {
        val color = if (setTint) {
            // KMK -->
            adapter.colorScheme.secondary
        } else {
            adapter.colorScheme.onSurface
            // KMK <--
        }

        // KMK -->
        binding.download.stateDescription = binding.root.context.stringResource(if (setTint) MR.strings.on else MR.strings.off)
        // KMK <--
        binding.download.drawable.setTint(color)
    }

    fun updateChapterUpdatesIcon(setTint: Boolean) {
        val color = if (setTint) {
            // KMK -->
            adapter.colorScheme.secondary
        } else {
            adapter.colorScheme.onSurface
            // KMK <--
        }

        // KMK -->
        binding.getChapterUpdates.stateDescription = binding.root.context.stringResource(if (setTint) MR.strings.on else MR.strings.off)
        // KMK <--
        binding.getChapterUpdates.drawable.setTint(color)
    }
}
