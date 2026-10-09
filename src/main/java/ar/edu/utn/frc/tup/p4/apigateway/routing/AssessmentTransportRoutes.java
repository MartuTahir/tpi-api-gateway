package ar.edu.utn.frc.tup.p4.apigateway.routing;

/** Shared route ids and metadata for the special assessment transport profiles. */
public final class AssessmentTransportRoutes {

    /** Route metadata key consumed by the transport filters. */
    public static final String METADATA_KEY = "gateway.assessment-transport";

    /** Stable route id for Git Smart HTTP. */
    public static final String GIT_ID = "assessment-git";

    /** Stable route id for the staged AI/SSE profile. */
    public static final String SSE_ID = "assessment-ai-sse";

    /** Service path segment is distinct from the discovery service id. */
    public static final String GIT_PATH = "/api/practical-challenge/assessment/git/**";

    /** Dedicated Git admission profile. */
    public static final String GIT = "git";

    /** Dedicated SSE admission profile. */
    public static final String SSE = "sse";

    private AssessmentTransportRoutes() {
    }
}
