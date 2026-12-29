package com.haroya.road.erasure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.haroya.road.community.api.PostErasure;
import com.haroya.road.device.api.AppleErasure;
import com.haroya.road.device.api.CurrentDevice;
import com.haroya.road.device.api.DeviceLifecycle;
import com.haroya.road.flag.api.FlagErasure;
import com.haroya.road.legacy.api.NoteErasure;
import com.haroya.road.moderation.api.EvidenceArchive;
import com.haroya.road.note.api.CardErasure;
import com.haroya.road.record.api.RecordErasure;
import com.haroya.road.season.api.SeasonErasure;
import com.haroya.road.showcase.api.WinterErasure;
import com.haroya.road.sighting.api.SightingErasure;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AccountErasureTest {
  private final DeviceLifecycle devices = mock(DeviceLifecycle.class);
  private final AppleErasure apple = mock(AppleErasure.class);
  private final EvidenceArchive moderation = mock(EvidenceArchive.class);
  private final NoteErasure legacy = mock(NoteErasure.class);
  private final PostErasure community = mock(PostErasure.class);
  private final CardErasure note = mock(CardErasure.class);
  private final FlagErasure flag = mock(FlagErasure.class);
  private final SightingErasure sighting = mock(SightingErasure.class);
  private final SeasonErasure season = mock(SeasonErasure.class);
  private final WinterErasure showcase = mock(WinterErasure.class);
  private final RecordErasure records = mock(RecordErasure.class);
  private final CurrentDevice owner = new CurrentDevice(UUID.randomUUID(), "owner", "mark");
  private final AccountErasure erasure =
      new AccountErasure(
          devices,
          apple,
          moderation,
          legacy,
          community,
          note,
          flag,
          sighting,
          season,
          showcase,
          records);

  @Test
  void userRequestQueuesRevocationBeforeRemovingContent() {
    when(apple.enqueue(owner.id())).thenReturn(true);
    var result = new ErasureController(erasure).erase(owner);
    assertThat(result.getStatusCode().value()).isEqualTo(204);
    assertThat(result.getHeaders().getFirst("Apple-Revoke")).isEqualTo("queued");
    verifyOrder();
  }

  @Test
  void appleNotificationUsesTheSameOrder() {
    erasure.appleDeleted(new AppleErasure.Requested(owner));
    verifyOrder();
  }

  private void verifyOrder() {
    var id = owner.id();
    var order =
        inOrder(
            apple,
            devices,
            records,
            legacy,
            community,
            note,
            flag,
            sighting,
            season,
            showcase,
            moderation);
    order.verify(apple).enqueue(id);
    order.verify(devices).beginErasure(owner);
    order.verify(records).erase(id);
    order.verify(legacy).erase(id);
    order.verify(community).erase(id);
    order.verify(note).erase(id);
    order.verify(flag).erase(id);
    order.verify(sighting).erase(id);
    order.verify(season).erase(id);
    order.verify(showcase).erase(id);
    order.verify(moderation).erase(owner);
    order.verify(devices).remove(id);
    order.verifyNoMoreInteractions();
  }
}
