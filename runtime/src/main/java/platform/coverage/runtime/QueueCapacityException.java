package platform.coverage.runtime;

/** Stable storage-capacity signal; never authorizes dropping pending or other-Cycle data. */
final class QueueCapacityException extends Exception {
    QueueCapacityException() {super("queue_full");}
}
