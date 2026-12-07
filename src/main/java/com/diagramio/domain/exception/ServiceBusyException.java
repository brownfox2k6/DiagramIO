package com.diagramio.domain.exception;

/** Tác vụ tạm thời bị từ chối vì tài nguyên đang bão hòa. */
public final class ServiceBusyException extends DomainException {

    public ServiceBusyException(String message) {
        super(message);
    }
}
