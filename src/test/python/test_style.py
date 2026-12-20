from dcsim_lab.prefabs import HOURS_BETWEEN_FAILURES, from_rarest
from dcsim_lab.style import compact, gib, hosts_label, log_axis, new_figure, paper_name, ratio_axis, trace_kind


def test_compact_reads_as_plain_numbers_across_magnitudes():
    values = (0.03, 0.1, 1, 30, 30_000, 100_000, 2_500_000, 3e9)

    assert [compact(value) for value in values] == ["0.03", "0.1", "1", "30", "30k", "100k", "2.5M", "3G"]


def test_compact_appends_the_unit_after_the_magnitude():
    assert compact(0.3, "x") == "0.3x"
    assert compact(20_000, " rows") == "20k rows"


def test_compact_keeps_three_significant_digits():
    assert compact(4541.22) == "4.54k"
    assert compact(28.2073) == "28.2"
    assert compact(1.9375) == "1.94"


def tick_labels(ax, which: str) -> list[str]:
    ax.figure.canvas.draw()
    labels = ax.get_xticklabels() if which == "x" else ax.get_yticklabels()
    return [label.get_text() for label in labels if label.get_text()]


def test_log_axis_labels_decades_only_whatever_the_span():
    fig, ax = new_figure(3, 2)
    ax.plot([0.5, 0.8, 1.1], [0, 1, 2])

    log_axis(ax, "x", "x")

    assert ax.get_xscale() == "log"
    assert set(tick_labels(ax, "x")) <= {"0.1x", "1x", "10x"}


def test_one_host_is_not_a_plural():
    assert [hosts_label(hosts) for hosts in (1, 16, 64.0)] == ["1 host", "16 hosts", "64 hosts"]


def test_failure_prefabs_run_from_the_rarest_failures_to_the_most_frequent():
    assert from_rarest(["Overnet03Exp", "mine", "Lanl05Exp", "G5k06Wbl"]) == [
        "Lanl05Exp",
        "G5k06Wbl",
        "Overnet03Exp",
        "mine",
    ]
    assert HOURS_BETWEEN_FAILURES["G5k06Exp"] == 32.41
    assert round(HOURS_BETWEEN_FAILURES["G5k06Wbl"], 1) == 31.1, "the mean of a Weibull fit, not its scale"
    assert len(HOURS_BETWEEN_FAILURES) == 36


def test_a_heap_is_given_in_gib_with_three_digits_at_most():
    assert [gib(megabytes) for megabytes in (512, 8192, 48000)] == ["0.5 GiB", "8 GiB", "46.9 GiB"]


def test_a_trace_has_the_name_that_the_paper_gives_it_and_any_other_trace_keeps_its_own():
    assert [paper_name(trace) for trace in ("marconi", "borg_week", "mine")] == ["Academic trace 1", "Industry trace 1", "mine"]
    assert [trace_kind(trace) for trace in ("marconi", "borg_week", "simple_workload", "mine")] == [
        "Academic trace",
        "Industry trace",
        "Single-task trace",
        "mine",
    ]


def test_a_ratio_axis_labels_each_doubling_within_two_decades_and_each_decade_beyond():
    _, ax = new_figure(3, 2)
    ratio_axis(ax, "x", 0.25, 8)
    ax.set_xlim(0.25, 8)
    assert {"0.25×", "0.5×", "1×", "2×", "4×", "8×"} <= set(tick_labels(ax, "x"))

    _, ax = new_figure(3, 2)
    ratio_axis(ax, "x", 0.5, 500)
    ax.set_xlim(0.5, 500)
    assert {"1×", "10×", "100×"} <= set(tick_labels(ax, "x")) and "2×" not in tick_labels(ax, "x")
