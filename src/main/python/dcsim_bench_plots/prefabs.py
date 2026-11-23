"""How often the failure prefabs of OpenDC fail: the mean time between two failures of each, in hours.

The results hold the name a grid gave to a failure model, not its spec. A grid usually names a prefab after itself,
and the figures then use these means to order the failure models from the rarest failures to the most frequent.
The parameters are those of `FailurePrefabSpec` in the OpenDC SDK, where the Failure Trace Archive gives them
(Javadi et al., JPDC 2013). Keep the two in step.
"""

from __future__ import annotations

from math import exp, gamma


def exponential(mean: float) -> float:
    return mean


def weibull(shape: float, scale: float) -> float:
    return scale * gamma(1 + 1 / shape)


def log_normal(mu: float, sigma: float) -> float:
    return exp(mu + sigma**2 / 2)


def gamma_mean(shape: float, scale: float) -> float:
    return shape * scale


# Per dataset, the distribution of the time between failures under each of the four fits
BETWEEN_FAILURES = {
    "G5k06": {"Exp": (32.41,), "Wbl": (0.48, 14.37), "LogN": (1.51, 2.42), "Gam": (0.34, 94.35)},
    "Lanl05": {"Exp": (1779.99,), "Wbl": (0.48, 816.60), "LogN": (5.56, 2.39), "Gam": (0.35, 5102.71)},
    "Ldns04": {"Exp": (141.06,), "Wbl": (0.51, 79.30), "LogN": (3.25, 2.33), "Gam": (0.39, 362.43)},
    "Microsoft99": {"Exp": (67.01,), "Wbl": (0.55, 35.30), "LogN": (2.62, 1.84), "Gam": (0.41, 162.19)},
    "Nd07cpu": {"Exp": (13.73,), "Wbl": (0.45, 4.16), "LogN": (0.30, 2.20), "Gam": (0.30, 46.16)},
    "Overnet03": {"Exp": (2.29,), "Wbl": (0.85, 2.04), "LogN": (0.19, 0.98), "Gam": (0.91, 2.53)},
    "Pl05": {"Exp": (159.49,), "Wbl": (0.33, 19.35), "LogN": (1.44, 2.86), "Gam": (0.20, 788.03)},
    "Skype06": {"Exp": (16.27,), "Wbl": (0.64, 10.86), "LogN": (1.60, 1.57), "Gam": (0.53, 30.79)},
    "Websites02": {"Exp": (11.85,), "Wbl": (0.46, 3.68), "LogN": (0.23, 2.02), "Gam": (0.31, 38.67)},
}

MEANS = {"Exp": exponential, "Wbl": weibull, "LogN": log_normal, "Gam": gamma_mean}

HOURS_BETWEEN_FAILURES = {
    f"{dataset}{fit}": MEANS[fit](*parameters)
    for dataset, fits in BETWEEN_FAILURES.items()
    for fit, parameters in fits.items()
}


def from_rarest(names: list[str]) -> list[str]:
    """The prefabs among `names` from the longest time between failures to the shortest, then the other names."""
    prefabs = [name for name in names if name in HOURS_BETWEEN_FAILURES]
    others = [name for name in names if name not in HOURS_BETWEEN_FAILURES]

    return sorted(prefabs, key=HOURS_BETWEEN_FAILURES.get, reverse=True) + others
