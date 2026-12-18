package com.eddyizm.tempus.homemusic

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.eddyizm.tempus.R
import com.eddyizm.tempus.databinding.ItemDislikedSongBinding
import com.eddyizm.tempus.glide.CustomGlideRequest
import com.eddyizm.tempus.subsonic.models.Child

/** Rows of the «Не нравятся» screen: the track and a button that takes the mark back. */
class DislikedSongsAdapter(private val onRemove: (Child) -> Unit) :
    RecyclerView.Adapter<DislikedSongsAdapter.ViewHolder>() {

    private val items = mutableListOf<Child>()

    fun setItems(songs: List<Child>) {
        items.clear()
        items.addAll(songs)
        notifyDataSetChanged()
    }

    fun remove(song: Child): Boolean {
        val index = items.indexOfFirst { it.id == song.id }
        if (index < 0) return false
        items.removeAt(index)
        notifyItemRemoved(index)
        return true
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemDislikedSongBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class ViewHolder(private val bind: ItemDislikedSongBinding) : RecyclerView.ViewHolder(bind.root) {
        fun bind(song: Child) {
            val context = bind.root.context
            bind.dislikedSongTitle.text = song.title?.takeIf { it.isNotBlank() } ?: song.id
            bind.dislikedSongSubtitle.text = song.artist.orEmpty()
            bind.dislikedSongRemove.contentDescription =
                context.getString(R.string.homemusic_disliked_remove)
            bind.dislikedSongRemove.setOnClickListener { onRemove(song) }
            CustomGlideRequest.Builder
                .from(context, song.coverArtId, CustomGlideRequest.ResourceType.Song)
                .build()
                .into(bind.dislikedSongCover)
        }
    }
}
