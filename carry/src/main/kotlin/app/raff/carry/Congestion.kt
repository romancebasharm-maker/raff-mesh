package app.raff.carry

/**
 * How hard this phone works the radio when a lot of phones are in range.
 *
 * Both values are meant to be read and changed by a person, not hunted for in the middle of the
 * forwarding code:
 *
 *  - [relayProbability] — the share of someone else's mail this phone passes on. 1.0 relays
 *    everything (the old behaviour); 0.75 skips one in four. Our own messages are never skipped:
 *    the writer's copy is the one that has to reach the recipient.
 *  - [maxOffersPerMinute] — a ceiling on how many copies this phone hands out in any one minute,
 *    original or relayed. 600, not 120: in a crowded hall one message to 50 phones is ~49 sends on
 *    its own, and a 120 ceiling measured 2 of 10 messages delivered in 3 minutes. 600 carries
 *    ten messages through a 50-phone crowd in one minute while still stopping a runaway phone. When the window is full the phone goes quiet for the rest of it; the
 *    packet stays in the store and the next tick offers it again, so nothing is lost. 0 = no ceiling.
 *
 * Spray-and-wait ([CarryNode]'s copies and handovers) already caps how many copies one message
 * makes. These two cap how hard the radio is worked when many messages and many phones meet at once.
 */
data class Congestion(
    val relayProbability: Double = 0.75,
    val maxOffersPerMinute: Int = 600,
)
