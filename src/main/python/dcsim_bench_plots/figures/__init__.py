"""One module per figure, each with a NAME and a render(data, out) that returns the PDF it wrote or None."""

from . import (
    components,
    composition,
    cores,
    export,
    fit,
    footprint,
    headroom,
    heap,
    sampling,
    throughput,
    timeline,
    topology,
)

ALL = (cores, components, fit, headroom, sampling, export, throughput, topology, footprint, heap, timeline, composition)
