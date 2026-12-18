package com.dualaudio.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

/** Adapter de um filme/série (card com pôster) dentro de uma row. */
class MovieAdapter(
    private var items: List<MetaItem>,
    private val onClick: (MetaItem) -> Unit,
) : RecyclerView.Adapter<MovieAdapter.VH>() {

    /** Se true, o primeiro item pede foco ao anexar (navegação TV). */
    var requestFocusOnAttach = false

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val card: View = v.findViewById(R.id.movie_card)
        val poster: ImageView = v.findViewById(R.id.movie_poster)
        val name: TextView = v.findViewById(R.id.movie_name)
        val year: TextView = v.findViewById(R.id.movie_year)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_movie, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.name.text = item.name
        holder.year.text = item.year ?: ""
        holder.year.visibility = if (item.year.isNullOrBlank()) View.GONE else View.VISIBLE
        val fallback = androidx.core.content.ContextCompat.getDrawable(
            holder.itemView.context, R.drawable.bg_poster_fallback
        )
        holder.poster.setImageDrawable(fallback)
        Glide.with(holder.poster)
            .load(item.poster)
            .centerCrop()
            .placeholder(fallback)
            .error(fallback)
            .into(holder.poster)
        holder.card.setOnClickListener { onClick(item) }
        holder.card.contentDescription = item.name
        holder.card.isFocusable = true
        holder.card.isFocusableInTouchMode = false
        holder.card.isClickable = true
    }

    override fun onAttachedToRecyclerView(rc: RecyclerView) {
        super.onAttachedToRecyclerView(rc)
        // Quando o primeiro item for anexado e a row pedir foco, foca o card.
        rc.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewDetachedFromWindow(view: View) {}
            override fun onChildViewAttachedToWindow(view: View) {
                if (requestFocusOnAttach && view == rc.getChildAt(0)) {
                    val card = view.findViewById<View>(R.id.movie_card) ?: return
                    card.post { card.requestFocus() }
                }
            }
        })
    }

    override fun getItemCount() = items.size

    fun update(newItems: List<MetaItem>) {
        items = newItems
        notifyDataSetChanged()
    }
}

/** Adapter da Home: rows verticais, cada uma com título + lista horizontal. */
class CatalogRowAdapter(
    private val rows: MutableList<Pair<String, List<MetaItem>>> = mutableListOf(),
    private val onMovieClick: (MetaItem) -> Unit,
) : RecyclerView.Adapter<CatalogRowAdapter.VH>() {

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val title: TextView = v.findViewById(R.id.row_title)
        val list: RecyclerView = v.findViewById(R.id.row_list)
        var innerAdapter: MovieAdapter? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_catalog_row, parent, false)
        val h = VH(v)
        val lm = androidx.recyclerview.widget.LinearLayoutManager(parent.context, androidx.recyclerview.widget.RecyclerView.HORIZONTAL, false)
        h.list.layoutManager = lm
        return h
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val (rawTitle, items) = rows[position]
        val title = UiText.clean(rawTitle)
        holder.title.text = title
        if (holder.innerAdapter == null) {
            holder.innerAdapter = MovieAdapter(items, onMovieClick)
            holder.list.adapter = holder.innerAdapter
        } else {
            (holder.innerAdapter as MovieAdapter).update(items)
        }
        holder.itemView.contentDescription = title
        // A primeira row e o primeiro item pedem foco após renderizar (TV)
        holder.innerAdapter?.requestFocusOnAttach = position == 0
    }

    override fun getItemCount() = rows.size

    fun setRows(newRows: List<Pair<String, List<MetaItem>>>) {
        rows.clear()
        rows.addAll(newRows)
        notifyDataSetChanged()
    }
}