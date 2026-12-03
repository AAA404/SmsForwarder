package cn.ppps.forwarder.adapter

import cn.ppps.forwarder.R
import com.xuexiang.xpage.base.XPageFragment
import com.xuexiang.xui.adapter.recyclerview.BaseRecyclerAdapter
import com.xuexiang.xui.adapter.recyclerview.RecyclerViewHolder

data class SenderChannelItem(
    val type: Int,
    val name: String,
    val fragmentClass: Class<out XPageFragment>,
    val iconRes: Int,
)

class WidgetItemAdapter(list: List<SenderChannelItem>) : BaseRecyclerAdapter<SenderChannelItem>(list) {

    public override fun getItemLayoutId(viewType: Int): Int {
        return R.layout.layout_widget_item
    }

    override fun bindData(holder: RecyclerViewHolder, position: Int, item: SenderChannelItem) {
        holder.text(R.id.item_name, item.name)
        if (item.iconRes != 0) {
            holder.image(R.id.item_icon, item.iconRes)
        }
    }
}
