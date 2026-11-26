package com.prism.launcher

import android.content.Context
import android.database.DataSetObserver
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Spinner
import android.widget.SpinnerAdapter

/**
 * A [Spinner] whose own row and dropdown rows follow Prism's chosen layout direction.
 *
 * The framework builds a Spinner's dropdown in a separate popup window from whatever
 * [android.content.Context] the Spinner was constructed with, and the item rows are created by the
 * caller's adapter with that same context. Changing the activity decor's direction therefore does
 * not reach the dropdown rows. This subclass does two things:
 *
 *  - constructs the Spinner with [PrismDirection.wrap], so the popup's resources resolve `start`
 *    and `end` the same way as the screen; and
 *  - wraps the adapter, setting the direction on every returned selected or dropdown view, so an
 *    adapter created with the plain activity context cannot put its rows back on the left.
 *
 * The adapter wrapper forwards data-set observers to the real adapter. That matters: a Spinner
 * registers here, and a call to `arrayAdapter.notifyDataSetChanged()` must still reach it.
 */
class PrismSpinner(
    context: Context,
    mode: Int = Spinner.MODE_DROPDOWN,
) : Spinner(PrismDirection.wrap(context), mode) {

    override fun setAdapter(adapter: SpinnerAdapter?) {
        super.setAdapter(adapter?.let(::RtlSpinnerAdapter))
    }

    private class RtlSpinnerAdapter(
        private val delegate: SpinnerAdapter,
    ) : BaseAdapter() {

        override fun getCount(): Int = delegate.count

        override fun getItem(position: Int): Any? = delegate.getItem(position)

        override fun getItemId(position: Int): Long = delegate.getItemId(position)

        override fun hasStableIds(): Boolean = delegate.hasStableIds()

        override fun getItemViewType(position: Int): Int = delegate.getItemViewType(position)

        override fun getViewTypeCount(): Int = delegate.viewTypeCount

        override fun isEmpty(): Boolean = delegate.isEmpty()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View? =
            delegate.getView(position, convertView, parent)?.also(::orient)

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup?): View? =
            delegate.getDropDownView(position, convertView, parent)?.also(::orient)

        override fun registerDataSetObserver(observer: DataSetObserver) {
            delegate.registerDataSetObserver(observer)
        }

        override fun unregisterDataSetObserver(observer: DataSetObserver) {
            delegate.unregisterDataSetObserver(observer)
        }

        private fun orient(view: View) {
            view.layoutDirection = PrismDirection.requested()
        }
    }
}
