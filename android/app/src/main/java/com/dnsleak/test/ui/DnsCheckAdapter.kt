package com.dnsleak.test.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.dnsleak.test.R
import com.dnsleak.test.databinding.ItemDnsCheckBinding
import com.dnsleak.test.service.CheckStatus
import com.dnsleak.test.service.DnsCheckEntry
import com.dnsleak.test.service.DnsProto

class DnsCheckAdapter(
    private var items: List<DnsCheckEntry> = emptyList(),
    private val onItemClick: (DnsCheckEntry) -> Unit
) : RecyclerView.Adapter<DnsCheckAdapter.ViewHolder>() {

    fun updateData(newItems: List<DnsCheckEntry>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemDnsCheckBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(private val binding: ItemDnsCheckBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: DnsCheckEntry) {
            val ctx = binding.root.context

            binding.tvCheckProto.text = item.proto.label
            if (item.proto == DnsProto.DOT) {
                binding.tvCheckProto.setBackgroundResource(R.drawable.badge_info_bg)
                binding.tvCheckProto.setTextColor(ContextCompat.getColor(ctx, R.color.accent_cyan))
            } else {
                binding.tvCheckProto.setBackgroundResource(R.drawable.badge_neutral_bg)
                binding.tvCheckProto.setTextColor(ContextCompat.getColor(ctx, R.color.on_surface))
            }

            binding.tvCheckTarget.text = item.target

            val subtitle = when {
                item.status == CheckStatus.FAIL && item.detail.isNotBlank() -> {
                    if (item.label.isNotBlank()) "${item.label} • ${item.detail}" else item.detail
                }
                item.label.isNotBlank() -> item.label
                else -> "Нажмите для копирования"
            }
            binding.tvCheckLabel.text = subtitle

            when (item.status) {
                CheckStatus.PENDING -> {
                    binding.tvCheckStatus.text = "—"
                    binding.tvCheckStatus.setBackgroundResource(R.drawable.badge_neutral_bg)
                    binding.tvCheckStatus.setTextColor(ContextCompat.getColor(ctx, R.color.on_surface_variant))
                }
                CheckStatus.CHECKING -> {
                    binding.tvCheckStatus.text = "..."
                    binding.tvCheckStatus.setBackgroundResource(R.drawable.badge_info_bg)
                    binding.tvCheckStatus.setTextColor(ContextCompat.getColor(ctx, R.color.accent_cyan))
                }
                CheckStatus.OK -> {
                    val ms = item.latencyMs ?: 0L
                    binding.tvCheckStatus.text = "$ms мс"
                    if (ms < 150) {
                        binding.tvCheckStatus.setBackgroundResource(R.drawable.badge_safe_bg)
                        binding.tvCheckStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_safe_text))
                    } else {
                        binding.tvCheckStatus.setBackgroundResource(R.drawable.badge_warning_bg)
                        binding.tvCheckStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning_text))
                    }
                }
                CheckStatus.FAIL -> {
                    binding.tvCheckStatus.text = "Блок"
                    binding.tvCheckStatus.setBackgroundResource(R.drawable.badge_leak_bg)
                    binding.tvCheckStatus.setTextColor(ContextCompat.getColor(ctx, R.color.status_leak_text))
                }
            }

            binding.root.setOnClickListener { onItemClick(item) }
        }
    }
}
