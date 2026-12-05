package com.tvmundo.plus

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

/** Coluna da esquerda: grupos (Favoritos, Todos, categorias ou países). */
class GroupAdapter(
    private val onSelect: (GroupItem) -> Unit,
) : RecyclerView.Adapter<GroupAdapter.VH>() {

    private var items: List<GroupItem> = emptyList()
    private var selectedKey: String? = null

    init {
        setHasStableIds(true)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<GroupItem>, selected: String?) {
        items = list
        selectedKey = selected
        notifyDataSetChanged()
    }

    fun setSelected(key: String) {
        val old = items.indexOfFirst { it.key == selectedKey }
        selectedKey = key
        val new = items.indexOfFirst { it.key == key }
        if (old >= 0) notifyItemChanged(old)
        if (new >= 0) notifyItemChanged(new)
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val label: TextView = v.findViewById(R.id.label)
        val count: TextView = v.findViewById(R.id.count)
    }

    override fun getItemId(position: Int): Long = items[position].key.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_group, parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = items[position]
        h.label.text = item.label
        h.count.text = item.count.toString()
        h.itemView.isSelected = item.key == selectedKey
        h.itemView.setOnClickListener {
            val pos = h.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onSelect(items[pos])
        }
    }

    override fun getItemCount(): Int = items.size
}

/** Linhas de canal: número, logo, nome, programa atual e barra de progresso. */
class ChannelRowAdapter(
    private val favorites: Favorites,
    private val onClick: (Int, View) -> Unit,
    private val onLongClick: (Int) -> Unit,
    private val onFocus: (Int) -> Unit,
) : RecyclerView.Adapter<ChannelRowAdapter.VH>() {

    var items: List<Channel> = emptyList()
        private set

    /** Canal tocando agora (marcado com ▶). */
    var playingUrl: String? = null

    init {
        setHasStableIds(true)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Channel>) {
        items = list
        notifyDataSetChanged()
    }

    /** Atualiza as linhas sem perder o foco (programa atual, favoritos, canal tocando). */
    fun refresh() = notifyItemRangeChanged(0, itemCount)

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val number: TextView = v.findViewById(R.id.number)
        val logo: ImageView = v.findViewById(R.id.logo)
        val name: TextView = v.findViewById(R.id.name)
        val prog: TextView = v.findViewById(R.id.prog)
        val progress: ProgressBar = v.findViewById(R.id.progress)
        val playing: ImageView = v.findViewById(R.id.playing)
        val fav: ImageView = v.findViewById(R.id.fav)
    }

    override fun getItemId(position: Int): Long = position.toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val h = VH(LayoutInflater.from(parent.context).inflate(R.layout.item_channel_row, parent, false))
        h.itemView.setOnClickListener { v ->
            val pos = h.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onClick(pos, v)
        }
        h.itemView.setOnLongClickListener {
            val pos = h.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) onLongClick(pos)
            true
        }
        h.itemView.setOnFocusChangeListener { _, hasFocus ->
            val pos = h.bindingAdapterPosition
            if (hasFocus && pos != RecyclerView.NO_POSITION) onFocus(pos)
        }
        return h
    }

    override fun onBindViewHolder(h: VH, position: Int) {
        val ch = items[position]
        h.number.text = (position + 1).toString()
        h.name.text = ch.name
        val now = System.currentTimeMillis()
        val cur = Epg.nowAndNext(ch, now).first
        if (cur != null) {
            h.prog.text = cur.title
            h.progress.progress = cur.percent(now)
            h.progress.visibility = View.VISIBLE
        } else {
            h.prog.text = ch.groups.joinToString(" · ") { GroupNames.label(it) }
            h.progress.visibility = View.GONE
        }
        h.fav.visibility = if (favorites.isFav(ch.url)) View.VISIBLE else View.GONE
        h.playing.visibility = if (ch.url == playingUrl) View.VISIBLE else View.GONE
        h.logo.load(ch.logo) {
            crossfade(true)
            placeholder(R.drawable.ic_tv)
            error(R.drawable.ic_tv)
            fallback(R.drawable.ic_tv)
        }
    }

    override fun getItemCount(): Int = items.size
}
