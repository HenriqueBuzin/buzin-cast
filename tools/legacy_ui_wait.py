"""Bounded retry for fresh legacy UI hierarchy observations."""
import time
import re

class UiHierarchyUnavailable(AssertionError):
    """UiAutomator has not exposed a fresh root yet."""


def wait_for_labels(read_tree, texts, timeout, contains=False, reveal=None):
    deadline=time.monotonic()+timeout
    actual=set()
    unavailable=None
    reveals=0
    while time.monotonic()<deadline:
        try:
            tree=read_tree()
            actual={node.get('text') for node in tree.iter()}
            unavailable=None
            if all(any(value and label in value for value in actual) if contains else label in actual for label in texts):
                return tree
            if reveal is not None and reveals<4:
                # Bounded scroll on the actual, freshly observed UI. A missing
                # status remains a failure; don't infer it from the button.
                if reveal(tree):reveals+=1
        except UiHierarchyUnavailable as error:
            # A cold API17 guest can transiently return a null root while the
            # Activity is starting. Retry a fresh dump, never a previous file.
            unavailable=error
        time.sleep(.2)
    if unavailable is not None:
        raise AssertionError('UI remained unavailable before the deadline: '+str(unavailable)) from unavailable
    raise AssertionError('Missing UI: '+repr(texts)+'; actual='+repr(actual))


def scroll_down(tree, swipe):
    """Reveal adjacent controls without jumping past them, including on API17."""
    scrolls=[node for node in tree.iter() if node.get('class')=='android.widget.ScrollView' and node.get('scrollable')=='true']
    if len(scrolls)!=1:return False
    bounds=re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',scrolls[0].get('bounds',''))
    if not bounds:return False
    x1,y1,x2,y2=map(int,bounds.groups())
    if x2<=x1 or y2-y1<90:return False
    x=(x1+x2)//2;bottom=y2-30
    swipe(x,bottom,x,max(y1+30,bottom-(y2-y1)//3))
    return True
