//! What's under the mouse along the edges of the window: the app draws its own title bar, so it
//! has to tell Windows which part drags, which resizes and which are the buttons.

/// The title bar's height and each button's width (pixels at 100%): `title-h` and `title-button-w`
/// in state.slint.
pub const HEIGHT: f64 = 36.0;
pub const BUTTON: f64 = 46.0;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Part {
    /// The app itself.
    Inside,
    /// Drags the window; a double-click maximizes it.
    Bar,
    Minimize,
    Maximize,
    Close,
    /// An edge or corner that resizes: (-1 left, 1 right, 0 neither; -1 top, 1 bottom, 0 neither).
    Edge(i32, i32),
}

/// The part at [x], [y] of a [width] × [height] window, all in screen pixels. [edge] is how wide the
/// resizing edges are; a maximized window has none, so its corner is the close button.
pub fn part((x, y): (i32, i32), (width, height): (i32, i32), scale: f64, edge: i32, maximized: bool) -> Part {
    if x < 0 || y < 0 || x >= width || y >= height {
        return Part::Inside;
    }
    let bar = (HEIGHT * scale).round() as i32;
    let button = (BUTTON * scale).round() as i32;
    if !maximized {
        // Along the buttons only a sliver of the top edge resizes, so they stay easy to hit.
        let on_buttons = y < bar && x >= width - 3 * button;
        let top = if on_buttons { (edge / 3).max(1) } else { edge };
        let side = |at: i32, size: i32, near: i32, far: i32| if at < near { -1 } else if at >= size - far { 1 } else { 0 };
        let (mut across, mut down) = (side(x, width, edge, if on_buttons { top } else { edge }), side(y, height, top, edge));
        // Corners reach twice as far along the edges, or they'd be hard to find.
        if down != 0 && across == 0 && !on_buttons {
            across = side(x, width, 2 * edge, 2 * edge);
        }
        if across != 0 && down == 0 && !on_buttons {
            down = side(y, height, 2 * edge, 2 * edge);
        }
        if (across, down) != (0, 0) {
            return Part::Edge(across, down);
        }
    }
    if y >= bar {
        return Part::Inside;
    }
    match (width - 1 - x) / button {
        0 => Part::Close,
        1 => Part::Maximize,
        2 => Part::Minimize,
        _ => Part::Bar,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(x: i32, y: i32, maximized: bool) -> Part {
        part((x, y), (1280, 820), 1.0, 8, maximized)
    }

    #[test]
    fn the_buttons_and_the_bar() {
        assert_eq!(at(1257, 18, false), Part::Close);
        assert_eq!(at(1211, 18, false), Part::Maximize);
        assert_eq!(at(1165, 18, false), Part::Minimize);
        assert_eq!(at(1141, 18, false), Part::Bar);
        assert_eq!(at(300, 35, false), Part::Bar);
        assert_eq!(at(300, 36, false), Part::Inside);
        assert_eq!(at(1257, 36, false), Part::Inside);
    }

    #[test]
    fn the_edges_resize() {
        assert_eq!(at(0, 400, false), Part::Edge(-1, 0));
        assert_eq!(at(1279, 400, false), Part::Edge(1, 0));
        assert_eq!(at(600, 0, false), Part::Edge(0, -1));
        assert_eq!(at(600, 819, false), Part::Edge(0, 1));
        assert_eq!(at(12, 2, false), Part::Edge(-1, -1));
        assert_eq!(at(1279, 0, false), Part::Edge(1, -1));
        assert_eq!(at(1270, 815, false), Part::Edge(1, 1));
        // Above a button: a sliver, then the button.
        assert_eq!(at(1257, 1, false), Part::Edge(0, -1));
        assert_eq!(at(1257, 3, false), Part::Close);
        assert_eq!(at(10, 400, false), Part::Inside);
    }

    /// Throwing the mouse into the corner of a maximized window closes it, as in any other app.
    #[test]
    fn a_maximized_window_has_no_edges() {
        assert_eq!(at(1279, 0, true), Part::Close);
        assert_eq!(at(0, 0, true), Part::Bar);
        assert_eq!(at(0, 400, true), Part::Inside);
        assert_eq!(at(1279, 819, true), Part::Inside);
    }

    #[test]
    fn a_bigger_scale_and_outside() {
        assert_eq!(part((1900, 50), (1920, 1230), 1.5, 12, false), Part::Close);
        assert_eq!(part((1780, 53), (1920, 1230), 1.5, 12, false), Part::Minimize);
        assert_eq!(part((1780, 54), (1920, 1230), 1.5, 12, false), Part::Inside);
        assert_eq!(at(-1, 10, false), Part::Inside);
        assert_eq!(at(1280, 10, true), Part::Inside);
    }

    /// The numbers drawn in Slint are the ones the mouse is checked against.
    #[test]
    fn the_drawn_bar_has_the_same_size() {
        let state = include_str!("../../ui/state.slint");
        assert!(state.contains(&format!("title-h: {HEIGHT}px;")));
        assert!(state.contains(&format!("title-button-w: {BUTTON}px;")));
    }
}
