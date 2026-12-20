package platform.coverage.runtime;

/** Frozen encoded request; worker creates it once, network reuses it without mutation. */
final class PreparedRequest {
    final String boundary;
    final byte[] body;
    PreparedRequest(String boundary, byte[] body) {this.boundary=boundary;this.body=body;}
}
