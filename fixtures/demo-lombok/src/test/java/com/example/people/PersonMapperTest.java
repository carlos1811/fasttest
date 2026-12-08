package com.example.people;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PersonMapperTest {

    @Test
    void mapsLombokEntityToDto() {
        Person person = new Person("Ada", "Lovelace", 36);
        PersonDto dto = PersonMapper.INSTANCE.toDto(person);
        assertEquals("Ada Lovelace", dto.getFullName());
        assertEquals(36, dto.getAge());
    }
}
