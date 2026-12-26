"""Bounded retry for fresh legacy UI hierarchy observations."""
import time

class UiHierarchyUnavailable(AssertionError):
    """UiAutomator has not exposed a fresh root yet."""


def wait_for_labels(read_tree, texts, timeout, contains=False):
    deadline=time.monotonic()+timeout
    actual=set()
    unavailable=None
    while time.monotonic()<deadline:
        try:
            tree=read_tree()
            actual={node.get('text') for node in tree.iter()}
            unavailable=None
            if all(any(value and label in value for value in actual) if contains else label in actual for label in texts):
                return tree
        except UiHierarchyUnavailable as error:
            # A cold API17 guest can transiently return a null root while the
            # Activity is starting. Retry a fresh dump, never a previous file.
            unavailable=error
        time.sleep(.2)
    if unavailable is not None:
        raise AssertionError('UI remained unavailable before the deadline: '+str(unavailable)) from unavailable
    raise AssertionError('Missing UI: '+repr(texts)+'; actual='+repr(actual))
