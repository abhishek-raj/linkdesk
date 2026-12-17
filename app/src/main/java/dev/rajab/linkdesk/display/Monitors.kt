package dev.rajab.linkdesk.display

import dev.rajab.linkdesk.displaylink.DisplayIds
import dev.rajab.linkdesk.displaylink.MonitorInfo
import dev.rajab.linkdesk.displaylink.OffMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Every monitor of every [backends], as one row: arranged by [setOrder] (monitor keys), the
 * others after them by backend and then in their backend's order, and numbered 1..n across all
 * of them. Per-monitor calls go to the backend that owns the monitor; settings go to all of
 * them. Each backend is told the numbers its monitors' cards show.
 *
 * Collects the backends' state in [scope]; [setOrder] is called on that scope's thread.
 */
class Monitors(private val backends: List<MonitorBackend>, scope: CoroutineScope) : MonitorBackend {
    private val lock = Any()
    private val lists = MutableList(backends.size) { index -> backends[index].monitors.value }
    private val offLists = MutableList(backends.size) { index -> backends[index].offMonitors.value }
    private var order: List<String> = emptyList()

    private val _monitors = MutableStateFlow<List<MonitorInfo>>(emptyList())
    override val monitors: StateFlow<List<MonitorInfo>> = _monitors.asStateFlow()

    private val _offMonitors = MutableStateFlow<List<OffMonitor>>(emptyList())
    override val offMonitors: StateFlow<List<OffMonitor>> = _offMonitors.asStateFlow()

    // Which backend each monitor that is on belongs to, by id. Read on frame threads.
    @Volatile
    private var owners: Map<String, MonitorBackend> = emptyMap()

    @Volatile
    override var onFrameWanted: ((String) -> Unit)? = null

    /** The order of monitors no setup places: by backend, then by port. */
    val portOrder: Comparator<MonitorInfo> =
        compareBy<MonitorInfo> { monitor -> backends.indexOf(owners[monitor.id]).let { if (it < 0) Int.MAX_VALUE else it } }
            .then(compareBy<MonitorInfo, String>(DisplayIds.ORDER) { it.id })

    init {
        for (backend in backends) backend.onFrameWanted = { id -> onFrameWanted?.invoke(id) }
        backends.forEachIndexed { index, backend ->
            scope.launch {
                backend.monitors.collect { list ->
                    synchronized(lock) {
                        lists[index] = list
                        update()
                    }
                }
            }
            scope.launch {
                backend.offMonitors.collect { list ->
                    synchronized(lock) {
                        offLists[index] = list
                        _offMonitors.value = offLists.flatten()
                    }
                }
            }
        }
    }

    // With the lock held.
    private fun update() {
        val owned = mutableMapOf<String, MonitorBackend>()
        lists.forEachIndexed { index, list -> list.forEach { owned[it.id] = backends[index] } }
        owners = owned
        val arranged = arrange(lists, order)
        _monitors.value = arranged
        for (backend in backends) {
            backend.setNumbers(arranged.filter { owned[it.id] === backend }.associate { it.id to it.number })
        }
    }

    override fun sinkFor(id: String): FrameSink =
        owners[id]?.sinkFor(id) ?: FrameSink { frame, changed -> owners[id]?.sinkFor(id)?.onFrame(frame, changed) }

    override fun setContent(id: String, content: Boolean) {
        owners[id]?.setContent(id, content)
    }

    override fun setCardNote(id: String, note: String?) {
        owners[id]?.setCardNote(id, note)
    }

    override fun setRequestedModes(modes: Map<String, DisplayMode>) = backends.forEach { it.setRequestedModes(modes) }

    override fun setOffMonitors(keys: Set<String>) = backends.forEach { it.setOffMonitors(keys) }

    override fun setOrder(order: List<String>) {
        synchronized(lock) {
            this.order = order
            update()
        }
        backends.forEach { it.setOrder(order) }
    }

    override fun identify() = backends.forEach { it.identify() }

    /** Numbers are given out here, so this does nothing. */
    override fun setNumbers(numbers: Map<String, Int>) = Unit

    companion object {
        /**
         * The monitors of every list (one per backend) in one row: those whose key is in [order]
         * as it says, then the others by list and in their list's order; numbered from 1.
         */
        fun arrange(lists: List<List<MonitorInfo>>, order: List<String>): List<MonitorInfo> {
            val position = order.withIndex().associate { (index, key) -> key to index }
            return lists.withIndex()
                .flatMap { (list, monitors) -> monitors.withIndex().map { (index, monitor) -> Triple(list, index, monitor) } }
                .sortedWith(
                    compareBy<Triple<Int, Int, MonitorInfo>> { position[it.third.identity.key] ?: Int.MAX_VALUE }
                        .thenBy { it.first }
                        .thenBy { it.second },
                )
                .mapIndexed { index, (_, _, monitor) -> monitor.copy(number = index + 1) }
        }
    }
}
