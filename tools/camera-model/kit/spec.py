"""What a camera is: measurements, and which parts it has where. How the parts are made is in parts.py.

Millimetres. x: to the right for somebody who looks at the lens, 0 in the middle of the body. d: depth, 0 at the flat
front of the body, positive towards the lens. z: up, 0 at the bottom plate. A part on the back is given by the same x,
which is therefore mirrored for somebody who looks at the back.
"""

from dataclasses import dataclass, field


@dataclass
class Shell:
    """The body without anything on it.

    Its outline from above is given twice, for the front and the back, both from the +x end to the -x end: a curve
    round the corner, stations between, and a curve round the other corner.
    """
    front_right: list  # (x, d) round the corner at +x, from the side to the front
    front_left: list  # from the front round to the side at -x: with the grip, if it has one
    back_right: list
    back_left: list
    stations: list  # x between the corners; close together where the deck changes its height
    front: list = field(default_factory=list)  # (x, d) of the front between the corners, where it is not flat
    back_depth: float = -32.4
    bulge: list = field(default_factory=list)  # (x, d) that the back stands out below, fading out up to the deck
    lean: float = 0.0  # how far the back of the top plate leans forward for each mm of height
    lean_from: float = 0.0  # z where that begins
    deck: list = field(default_factory=list)  # (x, z) of the top plate along x
    seam_low: float = 3.0  # between bottom plate and leatherette
    seam: float = 50.0  # between leatherette and top plate, at the front
    seam_back: float = 50.0  # and at the back of the -x side
    seam_step: tuple = (-14.0, -12.0)  # d where it goes from one to the other
    bevel: float = 0.5  # of the upper edge
    foot: list = field(default_factory=list)  # (inset, z) of the bottom plate's edge
    grip: tuple = ()  # what front_left turns into further down, and [(z, how much of it)] from top to bottom
    flare: list = field(default_factory=list)  # [(z, mm)] from top to bottom: how much further out the sides are at that height, where the leather stands proud
    flare_from: float = 50.0  # |x| where that begins
    corner_left: int = 11  # points round the corner at -x; more of them for a grip
    # For a body that is of another outline at every height, instead of [grip] and [flare]: [(z, {"front_left": [(x, d), ...], ...})] from the bottom
    # up, with those of the four curves above that differ there. They must start and end like theirs, but for another "back_depth", which can be
    # among them. Between two heights it is what lies between.
    sections: list = field(default_factory=list)


@dataclass
class Dial:
    """A dial that stands on the top plate."""
    node: str
    x: float
    d: float
    z: float  # of the deck it stands on
    neck: tuple  # radius, height above the deck
    grip: tuple  # radius, from, to: heights of the milled band
    face: tuple  # radius, height of the flat top
    marks: list  # what is engraved: (steps from the index, text, material)
    ticks: list  # steps from the index
    steps: int  # to a full turn
    clockwise: bool  # seen from above, the way the numbers count up
    index: float  # degrees from +x, counter-clockwise from above, where the index is
    text_radius: float  # where the marks begin; they run inwards from there
    text_size: float
    text_stretch: float = 1.0
    tick_radius: float = 0.0
    line_radius: float = 0.0  # of a fine line near the edge
    outward: bool = False  # the marks run from the middle to the edge
    lock: tuple = ()  # radius, height above the face, of the button in the middle that locks it
    tick_size: tuple = (0.6, 0.44)
    pitch: float = 1.05  # mm that one repeat of the grip covers: two rows of its pyramids


@dataclass
class Lens:
    x: float
    z: float
    outside: list  # of the barrel, back to front: (material, [(radius, d), ...]) or ("knurl", radius, from, to)
    # or ("ribs", radius, from, to, mm from rib to rib, material)
    inside: list  # the same, from the front ring inwards
    leaf_reach: float  # the leaves that close it; see LEAVES in parts.py
    leaf_pivot: float
    leaf_d: float
    glass: tuple  # radius, d, bulge of what is seen behind the leaves
    front_glass: tuple
    lettering: list  # (text, radius, d, size, middle of it in degrees, feet towards the middle?, length along the circle, and its material if not white)


@dataclass
class Button:
    x: float
    z: float
    ring: float
    radius: float
    height: float = 0.9
    mat: str = "silver"
    ring_mat: str = "silver_bright"
    label: str = ""
    label_size: float = 1.2
    ink: str = "ink_white"
    stretch: float = 0.82


@dataclass
class Camera:
    name: str
    title: str
    size: tuple  # published width, height and depth, for checking
    shell: Shell
    lens: Lens
    dials: list
    depth: float  # of the body alone; its middle becomes the middle of the model
    footprint: tuple  # width, and d of the furthest points at the front and the back: for the shadow
    build: object  # (camera, root, top plate, Surface) -> parts of the body, and a function that makes parts of the lens barrel
    release: object = None  # () -> where the shutter button moves from, and its parts
    dial_extras: object = None  # (dial, root) -> more parts for it, and what to do with its node or None
    hoods: list = field(default_factory=list)
    dress: dict = field(default_factory=dict)  # names of materials the kit uses, and what this body has instead of them: a black one no silver
    own_shadow: bool = False  # whether the one the X100V has, stretched to the footprint, would not do
    lift: float = 0.0  # how much higher all of it stands than its bottom plate would have it, because the lens reaches further down
