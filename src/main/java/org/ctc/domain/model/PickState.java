package org.ctc.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum PickState {
    MISSING("Not submitted"), SUBMITTED("Submitted"), RETURNED("Returned"), APPROVED("Approved");

    private final String label;
}
