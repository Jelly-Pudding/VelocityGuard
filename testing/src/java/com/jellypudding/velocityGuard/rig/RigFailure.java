package com.jellypudding.velocityGuard.rig;

// Something the rig itself could not do. A case that merely saw the wrong thing fails with expect.
final class RigFailure extends RuntimeException {

    RigFailure(String message) {
        super(message);
    }

    RigFailure(String message, Throwable cause) {
        super(message, cause);
    }
}
