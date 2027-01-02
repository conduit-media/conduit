//! A track with a filled part and a thumb. Dragging continues outside it.

use crate::theme::{self, alpha};
use crate::zoom::px;
use gpui::{
    App, Bounds, HitboxBehavior, IntoElement, MouseButton, MouseDownEvent, MouseMoveEvent,
    MouseUpEvent, Pixels, Rgba, canvas, div, prelude::*, relative,
};
use std::{cell::Cell, rc::Rc};

pub struct Look {
    /// The height of the track, and the size of the thumb.
    pub track: f32,
    pub thumb: f32,
    pub color: Rgba,
    /// A second, paler part of the track, from 0 to 1.
    pub buffered: f32,
    /// Places marked on the track, from 0 to 1.
    pub marks: Vec<f32>,
    /// A dark edge around the thumb.
    pub ring: bool,
}

/// `drag` gets the place from 0 to 1, and whether the mouse was let go. Its
/// owner keeps `dragging`.
pub fn slider(
    dragging: bool,
    fraction: f32,
    look: Look,
    drag: impl Fn(f32, bool, &mut App) + 'static,
) -> impl IntoElement {
    let drag = Rc::new(drag);
    let fraction = fraction.clamp(0., 1.);
    let Look {
        track,
        thumb,
        color,
        buffered,
        marks,
        ring,
    } = look;
    let part = |width: f32, color: Rgba| {
        div()
            .absolute()
            .left_0()
            .h_full()
            .w(relative(width.clamp(0., 1.)))
            .rounded_full()
            .bg(color)
    };
    div()
        .relative()
        .w_full()
        .h(px(thumb))
        .flex()
        .items_center()
        .cursor_pointer()
        .child(
            div()
                .relative()
                .w_full()
                .h(px(track))
                .rounded_full()
                .bg(alpha(theme::white(), 0.28))
                .child(part(buffered, alpha(theme::white(), 0.4)))
                .child(part(fraction, color))
                .children(marks.into_iter().map(|place| {
                    div()
                        .absolute()
                        .left(relative(place))
                        .ml(px(-track * 0.2))
                        .w(px(track * 0.4))
                        .h_full()
                        .bg(theme::black())
                })),
        )
        .child(
            div()
                .absolute()
                .left(relative(fraction))
                .ml(px(-thumb * fraction))
                .size(px(thumb))
                .rounded_full()
                .when(ring, |thumb| {
                    thumb.border_2().border_color(theme::zinc_900())
                })
                .bg(color),
        )
        .child(
            canvas(
                |bounds, window, _| window.insert_hitbox(bounds, HitboxBehavior::Normal),
                move |bounds: Bounds<Pixels>, hitbox, window, _| {
                    let at =
                        move |x: Pixels| ((x - bounds.origin.x) / bounds.size.width).clamp(0., 1.);
                    // These listeners stay until the next frame, so they also keep what
                    // changes before it: a click can start and end within one frame,
                    // and a move after the mouse was let go is not a drag.
                    let held = Rc::new(Cell::new(dragging));
                    let (press, pressed) = (drag.clone(), held.clone());
                    window.on_mouse_event(move |event: &MouseDownEvent, phase, window, cx| {
                        if phase.bubble()
                            && event.button == MouseButton::Left
                            && hitbox.is_hovered(window)
                        {
                            cx.stop_propagation();
                            pressed.set(true);
                            press(at(event.position.x), false, cx);
                        }
                    });
                    let (follow, following) = (drag.clone(), held.clone());
                    window.on_mouse_event(move |event: &MouseMoveEvent, phase, _, cx| {
                        if phase.capture() && following.get() {
                            follow(at(event.position.x), false, cx);
                        }
                    });
                    window.on_mouse_event(move |event: &MouseUpEvent, phase, _, cx| {
                        if phase.capture() && held.replace(false) {
                            drag(at(event.position.x), true, cx);
                        }
                    });
                },
            )
            .absolute()
            .inset_0(),
        )
}

#[cfg(test)]
mod tests {
    use super::*;
    use gpui::{Context, InputEvent, Modifiers, Render, TestAppContext, Window, point};

    /// Owns a slider as wide as the window, and keeps what it was told.
    #[derive(Default)]
    struct Owner {
        dragging: bool,
        calls: Vec<bool>,
    }

    impl Render for Owner {
        fn render(&mut self, _: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
            let this = cx.entity();
            let look = Look {
                track: 6.,
                thumb: 16.,
                color: theme::white(),
                buffered: 0.,
                marks: Vec::new(),
                ring: false,
            };
            slider(self.dragging, 0., look, move |_, done, cx| {
                this.update(cx, |this, cx| {
                    this.dragging = !done;
                    this.calls.push(done);
                    cx.notify();
                });
            })
        }
    }

    fn press(x: f32) -> MouseDownEvent {
        MouseDownEvent {
            button: MouseButton::Left,
            position: point(gpui::px(x), gpui::px(8.)),
            modifiers: Modifiers::default(),
            click_count: 1,
            first_mouse: false,
        }
    }

    fn release(x: f32) -> MouseUpEvent {
        MouseUpEvent {
            button: MouseButton::Left,
            position: point(gpui::px(x), gpui::px(8.)),
            modifiers: Modifiers::default(),
            click_count: 1,
        }
    }

    fn movement(x: f32, y: f32) -> MouseMoveEvent {
        MouseMoveEvent {
            position: point(gpui::px(x), gpui::px(y)),
            pressed_button: None,
            modifiers: Modifiers::default(),
        }
    }

    #[gpui::test]
    fn a_click_within_one_frame_ends_the_drag(cx: &mut TestAppContext) {
        let (owner, cx) = cx.add_window_view(|_, _| Owner::default());
        // Nothing is drawn until the end of an update.
        cx.update(|window, cx| {
            window.dispatch_event(press(20.).to_platform_input(), cx);
            window.dispatch_event(release(20.).to_platform_input(), cx);
            window.dispatch_event(movement(40., 8.).to_platform_input(), cx);
        });
        cx.simulate_event(movement(60., 8.));
        owner.read_with(cx, |owner, _| {
            assert!(!owner.dragging);
            assert_eq!(owner.calls, [false, true]);
        });
    }

    #[gpui::test]
    fn a_drag_continues_outside_the_slider(cx: &mut TestAppContext) {
        let (owner, cx) = cx.add_window_view(|_, _| Owner::default());
        cx.simulate_event(press(20.));
        cx.simulate_event(movement(40., 200.));
        cx.simulate_event(release(40.));
        cx.simulate_event(movement(60., 8.));
        owner.read_with(cx, |owner, _| assert_eq!(owner.calls, [false, false, true]));
    }
}
