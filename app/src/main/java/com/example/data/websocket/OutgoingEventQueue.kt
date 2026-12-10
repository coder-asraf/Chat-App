package com.example.data.websocket

import java.util.ArrayDeque
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OutgoingEventQueue @Inject constructor() {

    private val lock = Any()
    private val queue = ArrayDeque<String>()
    private val maxCapacity = 200

    fun enqueue(frameJson: String): Boolean {
        synchronized(lock) {
            if (queue.size >= maxCapacity) {
                queue.removeFirst()
            }
            queue.addLast(frameJson)
            return true
        }
    }

    fun drainAll(): List<String> {
        synchronized(lock) {
            val items = mutableListOf<String>()
            while (queue.isNotEmpty()) {
                items.add(queue.removeFirst())
            }
            return items
        }
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
        }
    }

    fun size(): Int = synchronized(lock) { queue.size }
}
