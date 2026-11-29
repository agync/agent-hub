//! HTTP/2 over a phone's Tendril session.
//!
//! The payloads of the session's data frames, in order, are one byte stream
//! each way, and that stream carries HTTP/2 with prior knowledge, the phone as
//! client and the hub as server. Requests and the event stream share the one
//! connection as HTTP/2 streams; nothing else is framed on top.

use std::sync::{Arc, Mutex as StdMutex, Weak};
use std::time::Duration;

use hyper_util::rt::{TokioExecutor, TokioIo};
use hyper_util::service::TowerToHyperService;
use tendril_core::policy::ProviderId;
use tendril_core::roster::Roster;
use tendril_runtime::{
    ConcurrentSession, ConcurrentV2Session, RouteSetSink, RuntimeError, SessionEvent,
};
use tokio::io::{AsyncReadExt, AsyncWriteExt};

/// The most bytes one data frame carries hub to phone, well under Tendril's
/// frame limit and HTTP/2's default frame size.
pub const CHUNK: usize = 16 * 1024;

/// How often the session's timers (rekey, grant checks) are advanced.
const TICK: Duration = Duration::from_secs(1);

/// A phone's established session, on whichever wire it connected. The two
/// session types answer the same calls, so the bridge, the live map and the
/// close path take this and never ask which wire it is.
#[derive(Clone)]
pub enum Session {
    V1(Arc<ConcurrentSession>),
    V2(Arc<ConcurrentV2Session>),
}

impl From<Arc<ConcurrentSession>> for Session {
    fn from(session: Arc<ConcurrentSession>) -> Self {
        Self::V1(session)
    }
}

impl From<Arc<ConcurrentV2Session>> for Session {
    fn from(session: Arc<ConcurrentV2Session>) -> Self {
        Self::V2(session)
    }
}

/// A [`Session`] the live map holds without keeping it open.
pub enum WeakSession {
    V1(Weak<ConcurrentSession>),
    V2(Weak<ConcurrentV2Session>),
}

impl WeakSession {
    pub fn upgrade(&self) -> Option<Session> {
        match self {
            Self::V1(weak) => weak.upgrade().map(Session::V1),
            Self::V2(weak) => weak.upgrade().map(Session::V2),
        }
    }

    /// Whether the session is gone: nothing holds it any more.
    pub fn is_gone(&self) -> bool {
        match self {
            Self::V1(weak) => weak.strong_count() == 0,
            Self::V2(weak) => weak.strong_count() == 0,
        }
    }
}

impl Session {
    pub fn downgrade(&self) -> WeakSession {
        match self {
            Self::V1(session) => WeakSession::V1(Arc::downgrade(session)),
            Self::V2(session) => WeakSession::V2(Arc::downgrade(session)),
        }
    }

    /// Whether `other` is this very session.
    pub fn is(&self, other: &Self) -> bool {
        match (self, other) {
            (Self::V1(a), Self::V1(b)) => Arc::ptr_eq(a, b),
            (Self::V2(a), Self::V2(b)) => Arc::ptr_eq(a, b),
            _ => false,
        }
    }

    pub fn provider_id(&self) -> ProviderId {
        match self {
            Self::V1(session) => session.provider_id(),
            Self::V2(session) => session.provider_id(),
        }
    }

    pub fn peer_route_seq(&self) -> Option<u64> {
        match self {
            Self::V1(session) => session.peer_route_seq(),
            Self::V2(session) => session.peer_route_seq(),
        }
    }

    /// Where the host's route sets go.
    pub fn route_sink(&self) -> Arc<dyn RouteSetSink> {
        match self {
            Self::V1(session) => session.clone(),
            Self::V2(session) => session.clone(),
        }
    }

    pub async fn send_data(&self, payload: &[u8]) -> Result<(), RuntimeError> {
        match self {
            Self::V1(session) => session.send_data(payload).await,
            Self::V2(session) => session.send_data(payload).await,
        }
    }

    pub async fn send_close(&self, code: u16, reason: &str) -> Result<(), RuntimeError> {
        match self {
            Self::V1(session) => session.send_close(code, reason).await,
            Self::V2(session) => session.send_close(code, reason).await,
        }
    }

    pub async fn next_event_locked_now(
        &self,
        roster: &StdMutex<Roster>,
    ) -> Result<Option<SessionEvent>, RuntimeError> {
        match self {
            Self::V1(session) => session.next_event_locked_now(roster).await,
            Self::V2(session) => session.next_event_locked_now(roster).await,
        }
    }

    pub async fn tick_locked(
        &self,
        now_unix: u64,
        roster: &StdMutex<Roster>,
    ) -> Result<(), RuntimeError> {
        match self {
            Self::V1(session) => session.tick_locked(now_unix, roster).await,
            Self::V2(session) => session.tick_locked(now_unix, roster).await,
        }
    }

    pub fn shutdown(&self) {
        match self {
            Self::V1(session) => session.shutdown(),
            Self::V2(session) => session.shutdown(),
        }
    }
}

/// Serve `app` over `session` until either side ends it.
pub async fn serve(session: Session, roster: Arc<StdMutex<Roster>>, app: axum::Router) {
    let (hub_side, pump_side) = tokio::io::duplex(CHUNK * 4);
    let (mut from_hub, mut to_hub) = tokio::io::split(pump_side);

    let inbound = {
        let session = session.clone();
        let roster = Arc::clone(&roster);
        async move {
            loop {
                match session.next_event_locked_now(&roster).await {
                    Ok(Some(SessionEvent::AppData(data))) => {
                        if to_hub.write_all(&data).await.is_err() {
                            break;
                        }
                    }
                    Ok(Some(SessionEvent::Closed { .. }) | None) | Err(_) => break,
                    Ok(Some(_)) => {}
                }
            }
            let _ = to_hub.shutdown().await;
        }
    };

    let outbound = {
        let session = session.clone();
        async move {
            let mut buf = vec![0u8; CHUNK];
            loop {
                match from_hub.read(&mut buf).await {
                    Ok(0) | Err(_) => break,
                    Ok(read) => {
                        if session.send_data(&buf[..read]).await.is_err() {
                            break;
                        }
                    }
                }
            }
        }
    };

    let ticks = {
        let session = session.clone();
        let roster = Arc::clone(&roster);
        async move {
            let mut every = tokio::time::interval(TICK);
            every.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            loop {
                every.tick().await;
                let now = tendril_runtime::announce::unix_ms() / 1000;
                if session.tick_locked(now, &roster).await.is_err() {
                    break;
                }
            }
        }
    };

    let http = hyper::server::conn::http2::Builder::new(TokioExecutor::new())
        .serve_connection(TokioIo::new(hub_side), TowerToHyperService::new(app));

    tokio::select! {
        () = inbound => {}
        () = outbound => {}
        () = ticks => {}
        _ = http => {}
    }
    session.shutdown();
}
