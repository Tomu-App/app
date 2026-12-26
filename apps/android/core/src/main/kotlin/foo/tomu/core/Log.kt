package foo.tomu.core

import java.util.logging.Logger

/** The only logger of :core. Messages name at most document id, seq and error code, never keys or content. */
internal val log: Logger = Logger.getLogger("foo.tomu.core")
