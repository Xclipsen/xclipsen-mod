"""The pictures of a trip as a job for the drawing client (SimVideo): the big one from outside, the small one through his eyes."""
FPS = 20
BIG, SMALL = (1120, 630), (476, 268)
SMALL_EVERY = 2  # it costs nearly as much as a big one
EYES = 100_000  # the numbers of the small pictures


def name(number, small=False):
    return f"{number + EYES if small else number:05d}.jpg"


def job(trip, camera, pictures, small=SMALL_EVERY, sizes=(BIG, SMALL), changes=()):
    """The job for the pictures at these (number, tick): the big ones forward, then the small ones back, so that he never jumps.
    `changes` are the blocks that change on the way: (tick, x, y, z, block)."""
    lines = [f"size {view} {width} {height}" for view, (width, height) in (("B", sizes[0]), ("C", sizes[0]), ("F", sizes[1]))]
    lines += ["block " + " ".join(map(str, change)) for change in changes]
    lines += [f"way 0 {x:.3f} {y:.3f} {z:.3f}" for x, y, z in (row["at"] for row in trip.rows)]
    shots, cuts = {False: [], True: []}, set()
    for number, tick in pictures:
        m = trip.moment(tick)
        yaw, pitch, cut, place = camera.at(tick)
        cuts.add(cut)
        player = f"{m['at'][0]:.4f} {m['at'][1]:.4f} {m['at'][2]:.4f} {m['yaw']:.3f} {m['pitch']:.3f} {m['slot']} {int(m['sneak'])} {m['eye']:.3f} {m['body']:.2f} {m['legs']:.4f} {m['swing']:.3f} {yaw:.3f} {pitch:.3f} 0 {tick:.3f}"
        shots[False].append(f"shot {number} {'C' if place else 'B'} {player} {cut}" + "".join(f" {value:.4f}" for value in place or ()))
        if small and number % small == 0:
            shots[True].append(f"shot {number + EYES} F {player} 0")
    for cut in sorted(cuts - {0}):
        lines += [f"cut {cut} {x} {y} {z} {end} {y} {z}" for x, y, z, end in camera.cuts[cut - 1].runs(camera.terrain)]
    return "\n".join(lines + shots[False] + shots[True][::-1]) + "\n"
