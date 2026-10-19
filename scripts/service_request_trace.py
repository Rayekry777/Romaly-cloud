"""Canonical trace fields covered by service request proofs."""
import re


TRACEPARENT = re.compile(r'00-((?!0{32})[a-f0-9]{32})-((?!0{16})[a-f0-9]{16})-(0[01])')


def signed_trace_context(traceparent):
    """Bind trace identity and flags while allowing an observer to create a child span."""
    match = TRACEPARENT.fullmatch(traceparent or '')
    if not match:
        return traceparent
    return f'00-{match.group(1)}-{match.group(3)}'
