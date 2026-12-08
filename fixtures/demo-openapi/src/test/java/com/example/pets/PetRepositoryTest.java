package com.example.pets;

import com.example.pets.model.Pet;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PetRepositoryTest {

    @Test
    void savesAndFindsPet() {
        PetRepository repo = new PetRepository();
        Pet pet = new Pet().id(7L).name("Rex");

        repo.save(pet);

        assertTrue(repo.findById(7L).isPresent());
        assertEquals("Rex", repo.findById(7L).get().getName());
    }
}
