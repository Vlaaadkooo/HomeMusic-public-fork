package com.eddyizm.tempus.homemusic

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.eddyizm.tempus.databinding.FragmentDislikedSongsBinding
import com.eddyizm.tempus.subsonic.models.Child

/**
 * «Не нравятся»: the durable 👎 marks, with a button that takes the mark back (online or with the outbox).
 * The list reloads on every mark change and gets titles/artists from the Hub when it answers.
 */
class DislikedSongsFragment : Fragment() {

    private var _bind: FragmentDislikedSongsBinding? = null
    private val bind get() = _bind!!

    private lateinit var adapter: DislikedSongsAdapter
    private val marksChanged = Runnable { reload() }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _bind = FragmentDislikedSongsBinding.inflate(inflater, container, false)
        return bind.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bind.toolbar.setNavigationOnClickListener { findNavController().navigateUp() }

        adapter = DislikedSongsAdapter { song ->
            HubDislikes.undislike(song)
            if (adapter.remove(song)) updateEmptyState()
        }
        bind.dislikedSongsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        bind.dislikedSongsRecyclerView.setHasFixedSize(true)
        bind.dislikedSongsRecyclerView.adapter = adapter

        HubDislikes.addChangeListener(marksChanged)
        reload()
        HubDislikes.refresh()
    }

    /** Shows [songs] on the screen; the empty state takes over when the list is empty. */
    fun submitList(songs: List<Child>) {
        _bind ?: return
        adapter.setItems(songs)
        updateEmptyState()
    }

    private fun reload() {
        if (_bind == null) return
        adapter.setItems(HubDislikes.dislikedTracks())
        updateEmptyState()
    }

    private fun updateEmptyState() {
        val empty = adapter.itemCount == 0
        bind.dislikedSongsRecyclerView.visibility = if (empty) View.GONE else View.VISIBLE
        bind.dislikedSongsEmpty.visibility = if (empty) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        HubDislikes.removeChangeListener(marksChanged)
        super.onDestroyView()
        _bind = null
    }
}
